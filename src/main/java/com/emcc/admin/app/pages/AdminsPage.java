package com.emcc.admin.app.pages;

import com.emcc.admin.app.service.ApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Owner-only page to add and remove admins (e.g. when the committee changes),
 * change roles, and reset passwords. Changes are saved in the shared database, so
 * they take effect on every laptop running the app straight away.
 */
public class AdminsPage {

    record AdminRow(long id, String name, String email, String role, boolean mustChange,
                    String added, String lastLogin, boolean you) {}

    private static final String ROLE_ADMIN = "Admin (e.g. treasurer)";
    private static final String ROLE_OWNER = "Owner (can manage admins)";
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a");

    public static Node createContent(BiConsumer<String, Node> detailUpdater, BiConsumer<String, String> messageUpdater) {
        Label header = new Label("Admins");
        header.getStyleClass().add("section-title");
        Label subtitle = new Label("Who can sign in to the EMCC Admin app. Owners manage this list; admins (like the treasurer) "
                + "use everything else. Changes apply on every laptop immediately.");
        subtitle.getStyleClass().add("section-subtitle");
        subtitle.setWrapText(true);

        TableView<AdminRow> table = new TableView<>();
        table.setPlaceholder(new Label("Loading admins…"));
        table.getColumns().setAll(List.of(
                col("Name", 170, r -> r.name() + (r.you() ? " (you)" : "")),
                col("Email", 220, AdminRow::email),
                col("Role", 80, r -> "OWNER".equals(r.role()) ? "Owner" : "Admin"),
                col("Status", 150, r -> r.mustChange() ? "Must set own password" : "Active"),
                col("Added", 150, AdminRow::added),
                col("Last sign-in", 150, AdminRow::lastLogin)));
        table.setPrefHeight(360);

        Label feedback = new Label();
        feedback.setWrapText(true);
        feedback.getStyleClass().add("detail-message");

        Button addBtn = new Button("Add Admin");
        Button resetBtn = new Button("Reset Password");
        Button roleBtn = new Button("Change Role");
        Button removeBtn = new Button("Remove Admin");
        for (Button b : List.of(addBtn, resetBtn, roleBtn, removeBtn)) b.getStyleClass().add("action-button");
        HBox actions = new HBox(10, addBtn, resetBtn, roleBtn, removeBtn);
        actions.setAlignment(Pos.CENTER_LEFT);

        Runnable[] reload = new Runnable[1];
        reload[0] = () -> async(ApiClient::listAdmins, json -> {
            List<AdminRow> rows = new ArrayList<>();
            for (JsonNode n : json) {
                rows.add(new AdminRow(n.path("id").asLong(), n.path("name").asText(""), n.path("email").asText(""),
                        n.path("role").asText("ADMIN"), n.path("mustChangePassword").asBoolean(false),
                        when(n.path("createdAt").asText("")), when(n.path("lastLoginAt").asText("")),
                        n.path("you").asBoolean(false)));
            }
            table.setItems(FXCollections.observableArrayList(rows));
            table.setPlaceholder(new Label("No admins."));
        }, err -> table.setPlaceholder(new Label("Could not load admins: " + err.getMessage())));

        Runnable updateButtons = () -> {
            AdminRow sel = table.getSelectionModel().getSelectedItem();
            resetBtn.setDisable(sel == null);
            roleBtn.setDisable(sel == null || sel.you());
            removeBtn.setDisable(sel == null || sel.you());
        };
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> updateButtons.run());
        updateButtons.run();

        addBtn.setOnAction(e -> detailUpdater.accept("Add Admin", addForm(feedback, reload[0])));

        resetBtn.setOnAction(e -> {
            AdminRow r = table.getSelectionModel().getSelectedItem();
            if (r == null || !confirm("Reset the password for " + r.name() + "?\n\nThey'll get a new temporary password "
                    + "by email and must choose their own at the next sign-in. Their current password stops working now.")) return;
            async(() -> ApiClient.resetAdminPassword(r.id()), res -> {
                showInviteResult(res, "Password reset for " + r.name() + ".", feedback);
                reload[0].run();
            }, err -> feedback.setText("Reset failed: " + err.getMessage()));
        });

        roleBtn.setOnAction(e -> {
            AdminRow r = table.getSelectionModel().getSelectedItem();
            if (r == null) return;
            String newRole = "OWNER".equals(r.role()) ? "ADMIN" : "OWNER";
            String label = "OWNER".equals(newRole) ? "an Owner (can manage admins)" : "an Admin (can't manage admins)";
            if (!confirm("Make " + r.name() + " " + label + "?")) return;
            async(() -> ApiClient.changeAdminRole(r.id(), newRole), res -> {
                feedback.setText(r.name() + " is now " + label + ". It takes effect on their next action.");
                reload[0].run();
            }, err -> feedback.setText("Change failed: " + err.getMessage()));
        });

        removeBtn.setOnAction(e -> {
            AdminRow r = table.getSelectionModel().getSelectedItem();
            if (r == null || !confirm("Remove " + r.name() + " (" + r.email() + ") as an admin?\n\n"
                    + "They'll be signed out and blocked on every laptop immediately.")) return;
            async(() -> { ApiClient.removeAdmin(r.id()); return null; }, res -> {
                feedback.setText(r.name() + " was removed and can no longer sign in.");
                reload[0].run();
            }, err -> feedback.setText("Remove failed: " + err.getMessage()));
        });

        messageUpdater.accept("Admins", "Add the new treasurer, remove outgoing committee members, or reset a forgotten "
                + "password. New admins get a temporary password by email and must set their own at first sign-in.");

        VBox root = new VBox(16, com.emcc.admin.app.util.Branding.pageHeader(header), subtitle, actions, feedback, table);
        root.setPadding(new Insets(18));
        reload[0].run();
        return root;
    }

    private static Node addForm(Label feedback, Runnable reload) {
        TextField name = new TextField();
        name.setPromptText("Full name");
        TextField email = new TextField();
        email.setPromptText("name@example.com");
        ComboBox<String> role = new ComboBox<>(FXCollections.observableArrayList(ROLE_ADMIN, ROLE_OWNER));
        role.setValue(ROLE_ADMIN);
        role.setMaxWidth(Double.MAX_VALUE);
        Label note = new Label("They'll receive a temporary password by email, then a sign-in code each time they sign in. "
                + "Use an email address only they can read.");
        note.setWrapText(true);
        note.getStyleClass().add("detail-text");
        Label status = new Label();
        status.setWrapText(true);
        status.getStyleClass().add("detail-message");

        Button save = new Button("Add Admin");
        save.setOnAction(e -> {
            save.setDisable(true);
            status.setText("Adding…");
            String r = ROLE_OWNER.equals(role.getValue()) ? "OWNER" : "ADMIN";
            async(() -> ApiClient.addAdmin(name.getText().trim(), email.getText().trim(), r), res -> {
                save.setDisable(false);
                showInviteResult(res, name.getText().trim() + " was added.", feedback);
                status.setText(feedback.getText());
                name.clear();
                email.clear();
                reload.run();
            }, err -> { save.setDisable(false); status.setText("Could not add: " + err.getMessage()); });
        });

        VBox form = new VBox(10, new Label("Name"), name, new Label("Email"), email, new Label("Role"), role, note, save, status);
        form.setPadding(new Insets(8));
        form.getStyleClass().add("detail-form");
        return form;
    }

    /** If the email couldn't be sent, show the temporary password once so it can be shared another way. */
    private static void showInviteResult(JsonNode res, String done, Label feedback) {
        String email = res.path("email").asText("");
        if (res.path("emailed").asBoolean(false)) {
            feedback.setText(done + " A temporary password was emailed to " + email + ".");
            return;
        }
        String temp = res.path("temporaryPassword").asText("");
        feedback.setText(done + " The email couldn't be sent — share the temporary password shown in the pop-up in person or by phone.");
        TextField pw = new TextField(temp);
        pw.setEditable(false);
        VBox box = new VBox(8, new Label("The email to " + email + " couldn't be sent. Give them this temporary password "
                + "in person or by phone (not by text or email). It works once — they must choose their own at sign-in."), pw);
        box.setPrefWidth(420);
        ((Label) box.getChildren().get(0)).setWrapText(true);
        Alert a = new Alert(Alert.AlertType.INFORMATION);
        a.setTitle("Temporary Password");
        a.setHeaderText(null);
        a.getDialogPane().setContent(box);
        a.showAndWait();
    }

    private static boolean confirm(String text) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        a.setHeaderText(null);
        return a.showAndWait().filter(b -> b == ButtonType.OK).isPresent();
    }

    private static String when(String iso) {
        if (iso == null || iso.isBlank()) return "—";
        try { return OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault()).format(WHEN); }
        catch (Exception e) { return iso; }
    }

    private static TableColumn<AdminRow, String> col(String title, double width, Function<AdminRow, String> value) {
        TableColumn<AdminRow, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cd -> new ReadOnlyStringWrapper(value.apply(cd.getValue())));
        c.setPrefWidth(width);
        return c;
    }

    private interface Call<T> { T run() throws Exception; }

    private static <T> void async(Call<T> call, Consumer<T> ok, Consumer<Throwable> fail) {
        Task<T> t = new Task<>() { @Override protected T call() throws Exception { return call.run(); } };
        t.setOnSucceeded(e -> ok.accept(t.getValue()));
        t.setOnFailed(e -> fail.accept(t.getException()));
        Thread th = new Thread(t, "admins-api");
        th.setDaemon(true);
        th.start();
    }
}
