package com.emcc.admin.app.pages.reports;

import com.emcc.admin.app.model.Member;
import com.emcc.admin.app.model.Payment;
import com.emcc.admin.app.model.SampleData;
import com.emcc.admin.app.util.CsvWriter;
import com.emcc.admin.app.util.DuesCalculator;
import com.emcc.admin.app.util.ReportExporter;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Monthly reconciliation: one row per member showing what the app recorded for the
 * month, what they owe for the year so far, and their opening balance — laid out so
 * the treasurer can tick each row against the paper ledger during the parallel run.
 */
public class ReconciliationTab {

    private static final String[] MONTHS = {"January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"};
    private static final String SHOW_ALL = "All members";
    private static final String SHOW_OWING = "Owing only";
    private static final String SHOW_NO_ACH = "ACH not set up";

    /** One member's line in the report. */
    record Row(String id, String name, String ach, BigDecimal dues, BigDecimal paidMonth, String methods,
               String status, BigDecimal ytdOwed, BigDecimal opening, String openingNote) {
        BigDecimal totalOwed() { return ytdOwed.add(opening); }
    }

    public static Node create() {
        VBox root = new VBox(16);
        root.setPadding(new Insets(20));

        Label title = new Label("Monthly Reconciliation");
        title.getStyleClass().add("section-title");
        Label subtitle = new Label("Compare each member's line with the paper ledger. Export the PDF, tick the "
                + "Paper OK column where they agree, note any differences, and sign it off.");
        subtitle.getStyleClass().add("section-subtitle");
        subtitle.setWrapText(true);

        ComboBox<String> yearBox = new ComboBox<>();
        yearBox.setPrefWidth(100);
        ComboBox<String> monthBox = new ComboBox<>(FXCollections.observableArrayList(MONTHS));
        monthBox.setPrefWidth(140);
        ComboBox<String> showBox = new ComboBox<>(FXCollections.observableArrayList(SHOW_ALL, SHOW_OWING, SHOW_NO_ACH));
        showBox.setValue(SHOW_ALL);
        showBox.setPrefWidth(160);

        HBox filterRow = new HBox(12, new Label("Year:"), yearBox, new Label("Month:"), monthBox,
                new Label("Show:"), showBox);
        filterRow.setAlignment(Pos.CENTER_LEFT);

        // ── Summary tiles ───────────────────────────────────────────────────
        Label expectedVal = tileValue(), collectedVal = tileValue(), statusVal = tileValue(),
              achVal = tileValue(), ytdVal = tileValue(), openingVal = tileValue();
        FlowPane tiles = new FlowPane(12, 12,
                tile("Expected this month", expectedVal), tile("Collected this month", collectedVal),
                tile("Paid / Underpaid / Missing", statusVal), tile("ACH set up", achVal),
                tile("Owed this year (to date)", ytdVal), tile("Opening balances", openingVal));

        // ── Table ───────────────────────────────────────────────────────────
        TableView<Row> table = new TableView<>();
        table.setPlaceholder(new Label("No members to show for this selection."));
        table.getColumns().setAll(List.of(
                col("Member ID", 95, Row::id),
                col("Name", 200, Row::name),
                col("ACH", 55, Row::ach),
                col("Dues", 70, r -> money(r.dues())),
                col("Paid (month)", 95, r -> money(r.paidMonth())),
                col("Method", 90, Row::methods),
                col("Status", 90, Row::status),
                col("Owed YTD", 85, r -> money(r.ytdOwed())),
                col("Opening Bal.", 90, r -> money(r.opening())),
                col("Total Owed", 90, r -> money(r.totalOwed())),
                col("Opening Details", 220, Row::openingNote)));
        table.setPrefHeight(460);

        Button exportCsvBtn = new Button("Export CSV");
        exportCsvBtn.getStyleClass().add("action-button");
        Button exportPdfBtn = new Button("Export PDF");
        exportPdfBtn.getStyleClass().add("action-button");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actionRow = new HBox(10, spacer, exportCsvBtn, exportPdfBtn);
        actionRow.setAlignment(Pos.CENTER_RIGHT);

        // Default to the current month, but never before tracking starts (Jan 2027)
        YearMonth start = YearMonth.from(LocalDate.now());
        if (start.isBefore(YearMonth.of(2027, 1))) start = YearMonth.of(2027, 1);
        final YearMonth initial = start;

        List<Row> allRows = new ArrayList<>();
        Runnable refresh = () -> {
            if (yearBox.getValue() == null || monthBox.getValue() == null) return;
            int year = Integer.parseInt(yearBox.getValue());
            int month = monthBox.getSelectionModel().getSelectedIndex() + 1;
            allRows.clear();
            allRows.addAll(buildRows(year, month));

            String show = showBox.getValue();
            List<Row> visible = allRows.stream().filter(r -> switch (show) {
                case SHOW_OWING -> r.totalOwed().signum() > 0;
                case SHOW_NO_ACH -> "No".equals(r.ach());
                default -> true;
            }).toList();
            table.setItems(FXCollections.observableArrayList(visible));

            BigDecimal expected = BigDecimal.ZERO, collected = BigDecimal.ZERO, ytd = BigDecimal.ZERO, opening = BigDecimal.ZERO;
            int paid = 0, under = 0, missing = 0, ach = 0;
            for (Row r : allRows) {
                if (!r.status().equals("Not due")) expected = expected.add(r.dues());
                collected = collected.add(r.paidMonth());
                ytd = ytd.add(r.ytdOwed());
                opening = opening.add(r.opening());
                switch (r.status()) { case "Paid" -> paid++; case "Underpaid" -> under++; case "Missing" -> missing++; default -> { } }
                if ("Yes".equals(r.ach())) ach++;
            }
            expectedVal.setText(money(expected));
            collectedVal.setText(money(collected));
            statusVal.setText(paid + " / " + under + " / " + missing);
            achVal.setText(ach + " of " + allRows.size());
            ytdVal.setText(money(ytd));
            openingVal.setText(money(opening));
        };

        Runnable populateYears = () -> {
            TreeSet<Integer> years = new TreeSet<>();
            years.add(initial.getYear());
            years.add(LocalDate.now().getYear());
            for (Payment p : SampleData.getPayments()) {
                LocalDate d = parseDate(p.getDate());
                if (d != null && d.getYear() >= 2027) years.add(d.getYear());
            }
            String prev = yearBox.getValue();
            yearBox.setItems(FXCollections.observableArrayList(
                    years.descendingSet().stream().map(String::valueOf).collect(Collectors.toList())));
            yearBox.setValue(prev != null && yearBox.getItems().contains(prev) ? prev : String.valueOf(initial.getYear()));
        };

        populateYears.run();
        monthBox.getSelectionModel().select(initial.getMonthValue() - 1);
        yearBox.setOnAction(e -> refresh.run());
        monthBox.setOnAction(e -> refresh.run());
        showBox.setOnAction(e -> refresh.run());
        SampleData.getMembers().addListener((ListChangeListener<Member>) c -> refresh.run());
        SampleData.getPayments().addListener((ListChangeListener<Payment>) c -> { populateYears.run(); refresh.run(); });
        refresh.run();

        exportCsvBtn.setOnAction(e -> ReportExporter.exportCsv(root.getScene().getWindow(),
                "EMCC_Reconciliation_" + yearBox.getValue() + "_" + monthBox.getValue() + ".csv",
                buildCsv(periodLabel(yearBox, monthBox), table.getItems(), expectedVal.getText(), collectedVal.getText(),
                        statusVal.getText(), achVal.getText(), ytdVal.getText(), openingVal.getText())));

        exportPdfBtn.setOnAction(e -> ReportExporter.exportPdf(root.getScene().getWindow(),
                "EMCC_Reconciliation_" + yearBox.getValue() + "_" + monthBox.getValue() + ".pdf", true, pdf -> {
                    pdf.orgHeader("Eritrean Muslims Community of Columbus (EMCC)");
                    pdf.title("Monthly Reconciliation: " + periodLabel(yearBox, monthBox));
                    pdf.generatedOn();
                    pdf.spacer(4);
                    pdf.keyValue("Expected this month", expectedVal.getText());
                    pdf.keyValue("Collected this month", collectedVal.getText());
                    pdf.keyValue("Paid / Underpaid / Missing", statusVal.getText());
                    pdf.keyValue("ACH set up", achVal.getText());
                    pdf.keyValue("Owed this year (to date)", ytdVal.getText());
                    pdf.keyValue("Opening balances", openingVal.getText());
                    if (!SHOW_ALL.equals(showBox.getValue())) pdf.keyValue("Showing", showBox.getValue());
                    pdf.spacer(8);
                    List<String[]> rows = table.getItems().stream().map(r -> new String[]{
                            r.id(), r.name(), r.ach(), money(r.dues()), money(r.paidMonth()), r.methods(), r.status(),
                            money(r.ytdOwed()), money(r.opening()), money(r.totalOwed()), "[   ]"}).toList();
                    pdf.table(new String[]{"Member ID", "Name", "ACH", "Dues", "Paid", "Method", "Status",
                                    "Owed YTD", "Opening", "Total Owed", "Paper OK"}, rows,
                            new float[]{1f, 2.4f, 0.6f, 0.8f, 0.8f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.7f});
                    pdf.spacer(10);
                    pdf.paragraph("Differences found (member ID and description):");
                    pdf.paragraph("______________________________________________________________________________________________");
                    pdf.paragraph("______________________________________________________________________________________________");
                    pdf.spacer(10);
                    pdf.paragraph("Prepared by: ______________________________   Date: ______________");
                    pdf.spacer(6);
                    pdf.paragraph("Reviewed by: ______________________________   Date: ______________");
                }));

        root.getChildren().addAll(title, subtitle, filterRow, tiles, actionRow, table);
        ScrollPane scroll = new ScrollPane(root);
        scroll.setFitToWidth(true);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        return scroll;
    }

    // ── Calculation ─────────────────────────────────────────────────────────

    static List<Row> buildRows(int year, int month) {
        LocalDate today = LocalDate.now();
        List<Payment> payments = SampleData.getPayments();
        List<Row> rows = new ArrayList<>();
        for (Member m : SampleData.getMembers()) {
            if (m.getMembershipId() == null || m.getMembershipId().isBlank()) continue;
            BigDecimal dues = DuesCalculator.duesFor(m);
            BigDecimal paidMonth = DuesCalculator.amountPaid(m, payments, year, month);

            String methods = payments.stream()
                    .filter(p -> "Completed".equalsIgnoreCase(p.getStatus()) && sameMember(m, p) && inMonth(p, year, month))
                    .map(Payment::getPaymentMethod).filter(s -> s != null && !s.isBlank())
                    .distinct().collect(Collectors.joining(", "));

            String status = switch (DuesCalculator.statusFor(m, payments, year, month, today)) {
                case PAID -> "Paid";
                case UNDERPAID -> "Underpaid";
                case MISSING -> "Missing";
                case NOT_DUE -> "Not due";
                case NO_DUES_SET -> "No dues set";
            };

            // Year-to-date: what's still owed for January..selected month after the year's
            // payments are applied in order — the same rule the Payments grid uses.
            BigDecimal ytdOwed = BigDecimal.ZERO;
            for (int k = 1; k <= month; k++) ytdOwed = ytdOwed.add(DuesCalculator.amountOwed(m, payments, year, k, today));

            rows.add(new Row(m.getMembershipId(), m.getName(), m.isAchSetUp() ? "Yes" : "No", dues, paidMonth,
                    methods, status, ytdOwed, DuesCalculator.parseAmount(m.getOpeningBalance()),
                    m.getOpeningBalanceNote() == null ? "" : m.getOpeningBalanceNote()));
        }
        rows.sort((a, b) -> a.id().compareTo(b.id()));
        return rows;
    }

    private static String buildCsv(String period, List<Row> rows, String expected, String collected, String status,
                                   String ach, String ytd, String opening) {
        CsvWriter csv = new CsvWriter();
        csv.raw("Eritrean Muslims Community of Columbus (EMCC)");
        csv.line("Monthly Reconciliation", period);
        csv.line("Generated", LocalDate.now().format(DateTimeFormatter.ofPattern("MMMM d, yyyy")));
        csv.blank();
        csv.line("Expected this month", expected);
        csv.line("Collected this month", collected);
        csv.line("Paid / Underpaid / Missing", status);
        csv.line("ACH set up", ach);
        csv.line("Owed this year (to date)", ytd);
        csv.line("Opening balances", opening);
        csv.blank();
        csv.line("Member ID", "Name", "ACH Set Up", "Monthly Dues", "Paid This Month", "Method", "Status",
                "Owed YTD", "Opening Balance", "Total Owed", "Opening Balance Details", "Matches Paper (Y/N)", "Notes");
        for (Row r : rows) {
            csv.line(r.id(), r.name(), r.ach(), plain(r.dues()), plain(r.paidMonth()), r.methods(), r.status(),
                    plain(r.ytdOwed()), plain(r.opening()), plain(r.totalOwed()), r.openingNote(), "", "");
        }
        return csv.toString();
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private static String periodLabel(ComboBox<String> year, ComboBox<String> month) {
        return month.getValue() + " " + year.getValue();
    }

    private static boolean sameMember(Member m, Payment p) {
        String id = m.getMembershipId();
        if (id != null && !id.isEmpty() && id.equals(p.getMemberId())) return true;
        return m.getName() != null && !m.getName().isEmpty() && m.getName().equals(p.getMemberName());
    }

    private static boolean inMonth(Payment p, int year, int month) {
        LocalDate d = parseDate(p.getDate());
        return d != null && d.getYear() == year && d.getMonthValue() == month;
    }

    private static LocalDate parseDate(String s) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDate.parse(s); } catch (Exception e) { return null; }
    }

    private static String money(BigDecimal v) {
        return "$" + String.format("%,.2f", v.setScale(2, RoundingMode.HALF_UP));
    }

    private static String plain(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static TableColumn<Row, String> col(String title, double width, Function<Row, String> value) {
        TableColumn<Row, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cd -> new ReadOnlyStringWrapper(value.apply(cd.getValue())));
        c.setPrefWidth(width);
        return c;
    }

    private static Label tileValue() {
        Label l = new Label("—");
        l.setStyle("-fx-font-size: 18px; -fx-font-weight: 700; -fx-text-fill: #1f2a48;");
        return l;
    }

    private static VBox tile(String label, Label value) {
        Label l = new Label(label);
        l.setStyle("-fx-font-size: 12px; -fx-text-fill: #7d8497;");
        VBox box = new VBox(4, l, value);
        box.getStyleClass().add("activity-card");
        box.setPadding(new Insets(12, 16, 12, 16));
        box.setMinWidth(190);
        return box;
    }
}
