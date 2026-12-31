package com.emcc.admin.app.pages;

import com.emcc.admin.app.model.Member;
import com.emcc.admin.app.model.Payment;
import com.emcc.admin.app.model.SampleData;
import com.emcc.admin.app.util.DuesCalculator;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class DashboardPage {

    public static Node createContent(Consumer<String> navigator) {
        VBox root = new VBox(18);
        root.setPadding(new Insets(18));

        Label header = new Label("EMCC Dashboard");
        header.getStyleClass().add("section-title");

        Label subtitle = new Label("Members, dues, bank deposits and assets for the Eritrean Muslims Community of Columbus.");
        subtitle.setWrapText(true);
        subtitle.getStyleClass().add("section-subtitle");

        VBox titleBox = new VBox(6, header, subtitle);
        titleBox.setFillWidth(true);
        HBox.setHgrow(titleBox, Priority.ALWAYS);

        Node logo = createLogo();
        HBox topRow = new HBox(16, titleBox, logo);
        topRow.setFillHeight(true);

        LocalDate today = LocalDate.now();
        int memberCount = (int) SampleData.getMembers().stream()
                .filter(m -> !m.getMembershipId().isEmpty() || !m.getName().isEmpty())
                .count();
        long pendingPayments = SampleData.getPayments().stream()
                .filter(p -> "Pending".equalsIgnoreCase(p.getStatus()))
                .filter(p -> {
                    if (p.getDate() == null || p.getDate().isEmpty()) return false;
                    try { return !LocalDate.parse(p.getDate()).isAfter(today); }
                    catch (Exception e) { return false; }
                })
                .count();
        int assetCount = SampleData.getAssets().size();

        List<Payment> allPayments = SampleData.getPayments();
        int currentYear = today.getYear();
        int currentMonth = today.getMonthValue();
        List<Member> owingMembers = SampleData.getMembers().stream()
                .filter(m -> !m.getMembershipId().isEmpty() || !m.getName().isEmpty())
                .filter(m -> {
                    DuesCalculator.Status status = DuesCalculator.statusFor(m, allPayments, currentYear, currentMonth, today);
                    return status == DuesCalculator.Status.MISSING || status == DuesCalculator.Status.UNDERPAID;
                })
                .collect(java.util.stream.Collectors.toList());

        HBox summaryRow = new HBox(14);
        summaryRow.setFillHeight(true);
        summaryRow.getChildren().addAll(
                createSummaryCard("Members", String.valueOf(memberCount), "Active members"),
                createSummaryCard("Assets", String.valueOf(assetCount), "Tracked items"),
                createSummaryCard("Pending payments", String.valueOf(pendingPayments), "Needs review"),
                createSummaryCard("Owe dues this month", String.valueOf(owingMembers.size()), "Needs follow-up")
        );

        HBox actions = new HBox(12,
                createActionButton("Manage Members", () -> navigator.accept("Manage Members")),
                createActionButton("Manage Assets", () -> navigator.accept("Manage Assets")),
                createActionButton("Review Payments", () -> navigator.accept("Manage Payments")),
                createActionButton("Monthly Reconciliation", () -> navigator.accept("Reports"))
        );

        List<Label> activityLabels = createRecentActivityLabels();
        VBox activityCard = createCard("Recent activity", activityLabels.toArray(new Label[0]));

        boolean anyDueThisMonth = SampleData.getMembers().stream()
                .anyMatch(m -> DuesCalculator.isActive(m, currentYear, currentMonth, today));
        VBox duesCard = anyDueThisMonth
                ? createOwingDuesCard(owingMembers, allPayments, currentYear, currentMonth)
                : createCard("Dues status — this month", new Label(trackingStartMessage(today)));

        VBox highlightCard = createAtAGlanceCard(today);

        root.getChildren().addAll(topRow, summaryRow, actions, duesCard, activityCard, highlightCard);
        return root;
    }

    /** Dues tracking starts on the earliest member start date (Jan 1, 2027 for the imported members). */
    private static String trackingStartMessage(LocalDate today) {
        LocalDate start = SampleData.getMembers().stream()
                .map(Member::getCreatedDate).filter(d -> d != null && !d.isEmpty())
                .map(d -> { try { return LocalDate.parse(d); } catch (Exception e) { return null; } })
                .filter(d -> d != null && d.isAfter(today))
                .min(LocalDate::compareTo).orElse(null);
        return start == null
                ? "No member owes dues this month."
                : "Dues tracking starts " + start.format(java.time.format.DateTimeFormatter.ofPattern("MMMM d, yyyy"))
                  + ". Nothing is owed before then except opening balances.";
    }

    /** Live figures from the member records, plus the bank deposits waiting to be assigned. */
    private static VBox createAtAGlanceCard(LocalDate today) {
        List<Member> members = SampleData.getMembers().stream()
                .filter(m -> !m.getMembershipId().isEmpty() || !m.getName().isEmpty())
                .collect(Collectors.toList());
        BigDecimal opening = BigDecimal.ZERO;
        int owingOpening = 0, achYes = 0, linked = 0;
        for (Member m : members) {
            BigDecimal b = DuesCalculator.parseAmount(m.getOpeningBalance());
            if (b.signum() > 0) { opening = opening.add(b); owingOpening++; }
            if (m.isAchSetUp()) achYes++;
            if (!m.getBankPayer().isEmpty()) linked++;
        }
        int achNo = members.size() - achYes;

        Label openingLabel = new Label(owingOpening == 0
                ? "Opening balances: none outstanding."
                : String.format("Opening balances: $%,.2f owed by %d member%s (from before dues tracking).",
                        opening, owingOpening, owingOpening == 1 ? "" : "s"));
        Label achLabel = new Label("ACH set up: " + achYes + " of " + members.size() + " members"
                + (achNo > 0 ? " — " + achNo + " to follow up." : "."));
        Label linkedLabel = new Label("Bank accounts linked: " + linked + " of " + members.size()
                + " members (their deposits match automatically).");
        Label unmatchedLabel = new Label("Bank deposits waiting to be assigned: checking…");

        javafx.concurrent.Task<Integer> task = new javafx.concurrent.Task<>() {
            @Override protected Integer call() throws Exception {
                return com.emcc.admin.app.service.ApiClient.getUnmatchedPayments().size();
            }
        };
        task.setOnSucceeded(e -> {
            int n = task.getValue();
            unmatchedLabel.setText(n == 0
                    ? "Bank deposits waiting to be assigned: none."
                    : "Bank deposits waiting to be assigned: " + n + " — see Manage Payments.");
        });
        task.setOnFailed(e -> unmatchedLabel.setText("Bank deposits waiting to be assigned: couldn't check right now."));
        Thread t = new Thread(task, "dashboard-unmatched");
        t.setDaemon(true);
        t.start();

        return createCard("EMCC at a glance", openingLabel, achLabel, linkedLabel, unmatchedLabel);
    }

    private static VBox createOwingDuesCard(List<Member> owingMembers, List<Payment> payments, int year, int month) {
        if (owingMembers.isEmpty()) {
            return createCard("Dues status — this month",
                    new Label("Everyone who owes dues this month has paid. Nice work."));
        }
        List<Label> rows = new ArrayList<>();
        int shown = Math.min(owingMembers.size(), 5);
        for (int i = 0; i < shown; i++) {
            Member member = owingMembers.get(i);
            BigDecimal owed = DuesCalculator.amountOwed(member, payments, year, month, LocalDate.now());
            rows.add(new Label(member.getName() + " owes $" + String.format("%.2f", owed) + " for this month."));
        }
        int remaining = owingMembers.size() - shown;
        if (remaining > 0) {
            Label more = new Label("... and " + remaining + " more member" + (remaining == 1 ? "" : "s") + ".");
            more.getStyleClass().add("detail-text");
            rows.add(more);
        }
        return createCard("Members who still owe dues this month", rows.toArray(new Label[0]));
    }

    public static Node createLogo() {
        ImageView icon = com.emcc.admin.app.util.Branding.emblem(120);
        icon.setStyle("-fx-effect: dropshadow(gaussian, rgba(0,0,0,0.25), 10, 0, 0, 3);");

        Label logomark = new Label("EMCC");
        logomark.setTextFill(Color.web("#144d29"));
        logomark.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-letter-spacing: 0.2em;");

        Label organizationName = new Label("Eritrean Muslims Community of Columbus, Ohio");
        organizationName.setTextFill(Color.web("#47525e"));
        organizationName.setStyle("-fx-font-size: 10px; -fx-text-alignment: center; -fx-wrap-text: true;");
        organizationName.setMaxWidth(160);

        VBox logoBox = new VBox(8, icon, logomark, organizationName);
        logoBox.setPadding(new Insets(12));
        logoBox.setStyle("-fx-alignment: center; -fx-background-color: white; -fx-background-radius: 18; -fx-border-color: rgba(31, 122, 77, 0.24); -fx-border-radius: 18;");
        return logoBox;
    }

    private static List<Label> createRecentActivityLabels() {
        List<Label> labels = new ArrayList<>();
        LocalDate today = LocalDate.now();
        String currentMonthName = today.getMonth().name().substring(0, 1)
                + today.getMonth().name().substring(1, 3).toLowerCase();

        Set<String> newMembers = SampleData.getMembers().stream()
                .filter(member -> member.getCreatedDate() != null && !member.getCreatedDate().isEmpty())
                .filter(member -> {
                    try {
                        LocalDate created = LocalDate.parse(member.getCreatedDate());
                        // The imported members all start on the tracking start date — not "new"
                        return !created.isAfter(today) && created.isAfter(today.minusDays(30))
                                && created.isAfter(LocalDate.of(2027, 1, 1));
                    } catch (Exception ex) {
                        return false;
                    }
                })
                .map(Member::getName)
                .collect(Collectors.toCollection(TreeSet::new));

        Set<String> pendingPayments = new TreeSet<>();
        Set<String> completedPayments = new TreeSet<>();
        Set<String> overduePayments = new TreeSet<>();
        for (Payment payment : SampleData.getPayments()) {
            if (payment.getStatus() == null) {
                continue;
            }
            if (payment.getDate() == null || payment.getDate().isEmpty()) {
                if ("Pending".equalsIgnoreCase(payment.getStatus())) {
                    pendingPayments.add(payment.getMemberName() + " has a pending payment with no date assigned.");
                }
                continue;
            }
            LocalDate paymentDate;
            try {
                paymentDate = LocalDate.parse(payment.getDate());
            } catch (Exception ex) {
                continue;
            }
            if (paymentDate.getYear() == today.getYear() && paymentDate.getMonth() == today.getMonth()) {
                if ("Pending".equalsIgnoreCase(payment.getStatus())) {
                    pendingPayments.add(payment.getMemberName() + " has a pending payment for " + currentMonthName + ".");
                } else if ("Completed".equalsIgnoreCase(payment.getStatus())) {
                    completedPayments.add(payment.getMemberName() + " completed payment for " + currentMonthName + ".");
                }
            } else if (paymentDate.isBefore(today.withDayOfMonth(1)) && "Pending".equalsIgnoreCase(payment.getStatus())) {
                overduePayments.add(payment.getMemberName() + " has an overdue payment from "
                        + paymentDate.getMonth().name().substring(0, 1)
                        + paymentDate.getMonth().name().substring(1, 3).toLowerCase()
                        + ".");
            }
        }

        newMembers.forEach(name -> labels.add(new Label(name + " joined EMCC.")));
        pendingPayments.forEach(item -> labels.add(new Label(item)));
        completedPayments.forEach(item -> labels.add(new Label(item)));
        overduePayments.forEach(item -> labels.add(new Label(item)));

        if (labels.isEmpty()) {
            labels.add(new Label("No recent activity yet. Everything looks up to date."));
        }

        if (labels.size() <= 4) return labels;
        int extra = labels.size() - 4;
        List<Label> result = new ArrayList<>(labels.subList(0, 4));
        Label moreLabel = new Label("... and " + extra + " more item" + (extra == 1 ? "" : "s"));
        moreLabel.getStyleClass().add("detail-text");
        result.add(moreLabel);
        return result;
    }

    private static VBox createSummaryCard(String title, String value, String caption) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("summary-title");
        Label valueLabel = new Label(value);
        valueLabel.getStyleClass().add("summary-value");
        Label captionLabel = new Label(caption);
        captionLabel.getStyleClass().add("summary-caption");

        VBox card = new VBox(8, titleLabel, valueLabel, captionLabel);
        card.setPadding(new Insets(16));
        card.getStyleClass().add("summary-card");
        VBox.setVgrow(card, Priority.ALWAYS);
        return card;
    }

    private static Button createActionButton(String label, Runnable action) {
        Button button = new Button(label);
        button.getStyleClass().add("action-button");
        button.setOnAction(event -> action.run());
        return button;
    }

    private static VBox createCard(String title, Label... content) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("card-title");

        VBox card = new VBox(10);
        card.setPadding(new Insets(16));
        card.getStyleClass().add("activity-card");
        card.getChildren().add(titleLabel);
        card.getChildren().addAll(content);
        return card;
    }
}
