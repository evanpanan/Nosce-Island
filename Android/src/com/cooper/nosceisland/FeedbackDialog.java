package com.cooper.nosceisland;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

final class FeedbackDialog {
    private final MainActivity activity;
    private final IslandUi ui;
    private String submissionID;
    private String lastMessage = "";
    private String lastContact = "";

    FeedbackDialog(MainActivity activity, IslandUi ui) {
        this.activity = activity;
        this.ui = ui;
    }

    void show() {
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(23), ui.dp(6), ui.dp(23), 0);
        EditText message = field("描述你的问题或建议", 1200);
        message.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        message.setMinLines(4);
        EditText contact = field("联系方式（选填）", 120);
        contact.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        TextView note = ui.text(text("随反馈发送 App 版本和平台。"), 13, ui.secondary, false);
        content.addView(message);
        ui.add(content, contact, 10);
        ui.add(content, note, 10);

        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(text("意见反馈"))
                .setView(content).setNegativeButton(text("取消"), null)
                .setPositiveButton(text("发送反馈"), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String body = message.getText().toString().trim();
            String reply = contact.getText().toString().trim();
            if (body.codePointCount(0, body.length()) < 3) {
                message.setError(text("请填写至少 3 个字符。"));
                message.requestFocus();
                return;
            }
            if (!body.equals(lastMessage) || !reply.equals(lastContact) || submissionID == null) {
                submissionID = UUID.randomUUID().toString();
                lastMessage = body;
                lastContact = reply;
            }
            send(dialog, message, contact, note, submissionID, body, reply);
        }));
        dialog.show();
    }

    private EditText field(String hint, int maxLength) {
        EditText input = new EditText(activity);
        input.setHint(text(hint));
        input.setContentDescription(text(hint));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        input.setTextSize(15);
        input.setTextColor(ui.ink);
        input.setHintTextColor(ui.secondary);
        return input;
    }

    private String text(String key) { return IslandLanguage.text(activity, key); }

    private void send(AlertDialog dialog, EditText message, EditText contact, TextView note,
                      String identifier, String body, String reply) {
        View send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        View cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        dialog.setCancelable(false);
        send.setEnabled(false);
        cancel.setEnabled(false);
        message.setEnabled(false);
        contact.setEnabled(false);
        note.setText(text("正在发送…"));
        String version = AndroidUpdates.versionName(activity);
        new Thread(() -> {
            boolean success = submit(version, identifier, body, reply);
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || activity.isDestroyed()) return;
                if (success) {
                    dialog.dismiss();
                    new AlertDialog.Builder(activity).setMessage(text("感谢反馈，已收到。"))
                            .setPositiveButton(text("完成"), null).show();
                } else {
                    dialog.setCancelable(true);
                    send.setEnabled(true);
                    cancel.setEnabled(true);
                    message.setEnabled(true);
                    contact.setEnabled(true);
                    note.setText(text("发送失败，内容已保留。请重试。"));
                }
            });
        }, "nosce-feedback").start();
    }

    private static boolean submit(String version, String identifier, String message, String contact) {
        HttpURLConnection connection = null;
        try {
            JSONObject json = new JSONObject();
            json.put("id", identifier);
            json.put("platform", "android");
            json.put("version", version);
            json.put("message", message);
            json.put("contact", contact);
            byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
            connection = (HttpURLConnection) new URL("https://island.nosce.xyz/v1/feedback").openConnection();
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream writer = connection.getOutputStream()) { writer.write(body); }
            return connection.getResponseCode() == 201;
        } catch (Exception error) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
