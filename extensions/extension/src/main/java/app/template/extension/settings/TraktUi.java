package app.template.extension.settings;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import app.template.extension.trakt.TraktClient;
import app.template.extension.trakt.TraktStore;
import app.template.extension.trakt.TraktSync;
import app.template.extension.ui.ThemedDialogPanel;

import java.io.IOException;

/**
 * Connect and manage the Trakt account. Trakt has no public client for sideloaded apps, so the user
 * registers their own free API app and signs in with its device code (no redirect page needed).
 */
final class TraktUi {
    private static final String APPS_URL = "https://developer.trakt.tv/apps";

    private TraktUi() {}

    static void open(ModSettingsActivity context) {
        Prefs.load(context);
        if (TraktSync.connected(context)) manage(context);
        else setup(context);
    }

    private static void setup(ModSettingsActivity context) {
        ThemedDialogPanel panel = new ThemedDialogPanel(context, "Connect Trakt");
        TextView help = panel.text("BodyMedium", panel.secondary);
        help.setText("Trakt needs your own free API app. Create one on Trakt and paste its Client ID below. "
                + "Device-code sign-in does not use the Redirect URI; if the form requires one, use "
                + "urn:ietf:wg:oauth:2.0:oob. Older apps may also have a Client Secret; paste it if shown. "
                + "New apps have no Client Secret, so leave that field empty.");
        help.setPadding(panel.dp(8), panel.dp(8), panel.dp(8), panel.dp(12));
        panel.body.addView(help);
        panel.body.addView(panel.action("Open Trakt developer apps", false, () -> browse(context, APPS_URL)));

        EditText id = field(panel, "Client ID", false);
        panel.body.addView(id);
        EditText secret = field(panel, "Client Secret (leave empty if not issued)", true);
        panel.body.addView(secret);

        TextView status = status(panel);
        panel.body.addView(status);
        panel.body.addView(panel.action("Connect", true, () -> {
            String clientId = id.getText().toString().trim();
            String clientSecret = secret.getText().toString().trim();
            if (!validCredential(clientId)) {
                id.setError("Enter the Client ID exactly as shown in your Trakt API app."); return;
            }
            if (!clientSecret.isEmpty() && !validCredential(clientSecret)) {
                secret.setError("Enter the Client Secret exactly as shown, or leave it empty if Trakt didn't issue one."); return;
            }
            panel.dialog.dismiss();
            pair(context, clientId, clientSecret);
        }));
        panel.show(0);
    }

    /** Device flow: show a code, wait for the user to approve it on trakt.tv, then store the tokens. */
    private static void pair(ModSettingsActivity context, String clientId, String clientSecret) {
        ThemedDialogPanel panel = new ThemedDialogPanel(context, "Connect Trakt");
        TextView step = panel.text("BodyMedium", panel.secondary);
        step.setPadding(panel.dp(8), panel.dp(8), panel.dp(8), panel.dp(8));
        step.setText("Contacting Trakt…");
        step.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.body.addView(step);

        TextView code = panel.text("TitleLarge", panel.primary);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        code.setLetterSpacing(0.15f);
        code.setGravity(Gravity.CENTER);
        code.setTextIsSelectable(true);
        code.setPadding(panel.dp(8), panel.dp(8), panel.dp(8), panel.dp(16));
        code.setVisibility(View.GONE);
        panel.body.addView(code);

        TextView open = panel.action("Open Trakt activation page", true, null);
        TextView copy = panel.action("Copy code", false, null);
        open.setVisibility(View.GONE);
        copy.setVisibility(View.GONE);
        panel.body.addView(open);
        panel.body.addView(copy);

        final boolean[] cancelled = {false};
        panel.dialog.setOnDismissListener(d -> cancelled[0] = true);
        panel.show(0);

        new Thread(() -> {
            try {
                TraktClient.DeviceCode device = TraktClient.deviceCode(clientId);
                context.runOnUiThread(() -> {
                    if (cancelled[0]) return;
                    step.setText("On Trakt, enter this code and approve access:");
                    code.setText(device.userCode);
                    code.setVisibility(View.VISIBLE);
                    open.setVisibility(View.VISIBLE);
                    copy.setVisibility(View.VISIBLE);
                    open.setOnClickListener(v -> browse(context, device.verificationUrl));
                    copy.setOnClickListener(v -> {
                        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText("Trakt code", device.userCode));
                            Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show();
                        }
                    });
                });

                long deadline = System.currentTimeMillis() + device.expiresIn * 1000L;
                long interval = device.interval * 1000L;
                while (!cancelled[0] && System.currentTimeMillis() < deadline) {
                    Thread.sleep(interval);
                    if (cancelled[0]) return;
                    try {
                        TraktClient.Token token = TraktClient.pollToken(clientId, clientSecret, device.deviceCode);
                        if (token == null) continue;
                        String username = TraktClient.username(clientId, token.accessToken);
                        TraktStore.save(context, TraktStore.Credentials.create(clientId, clientSecret, token, username));
                        context.runOnUiThread(() -> {
                            if (cancelled[0]) return;
                            Prefs.putBoolean(Prefs.KEY_TRAKT_SYNC, true);
                            panel.dialog.dismiss();
                            manage(context);
                        });
                        return;
                    } catch (TraktClient.ApiException e) {
                        if (e.status == 429) { interval += 5000L; continue; }
                        fail(context, panel, step, cancelled, e.getMessage());
                        return;
                    } catch (IOException transientFailure) {
                        // Keep polling: the connection may come back before the code expires.
                    }
                }
                if (!cancelled[0]) fail(context, panel, step, cancelled, "The code expired. Start again.");
            } catch (TraktClient.ApiException e) {
                fail(context, panel, step, cancelled, e.getMessage());
            } catch (IOException e) {
                fail(context, panel, step, cancelled, "Couldn't reach Trakt. Check your connection and try again.");
            } catch (InterruptedException ignored) {
            } catch (Exception e) {
                fail(context, panel, step, cancelled, "Couldn't save the Trakt sign-in. Try again.");
            }
        }, "morphe-trakt-connect").start();
    }

    private static void fail(ModSettingsActivity context, ThemedDialogPanel panel, TextView step,
                             boolean[] cancelled, String message) {
        context.runOnUiThread(() -> {
            if (cancelled[0]) return;
            step.setText(message);
            panel.body.addView(panel.action("Try again", true, () -> {
                panel.dialog.dismiss();
                setup(context);
            }));
        });
    }

    private static void manage(ModSettingsActivity context) {
        ThemedDialogPanel panel = new ThemedDialogPanel(context, "Trakt sync");
        TraktStore.Credentials account = TraktStore.get(context);
        TextView status = status(panel);
        StringBuilder text = new StringBuilder(account != null && account.username != null
                ? "Connected as " + account.username : "Connected to Trakt");
        int waiting = TraktSync.pendingCount(context);
        if (waiting > 0) {
            text.append("\n").append(waiting).append(waiting == 1 ? " change is" : " changes are")
                    .append(" waiting for a connection and will be sent the next time you open a film page.");
        }
        status.setText(text);
        panel.body.addView(status);

        CheckBox box = new CheckBox(context);
        box.setText("Mark films watched on Trakt");
        box.setTextColor(panel.primary);
        box.setButtonTintList(ColorStateList.valueOf(panel.accent));
        box.setChecked(Prefs.getBoolean(Prefs.KEY_TRAKT_SYNC, true));
        box.setMinHeight(panel.dp(48));
        box.setPaddingRelative(panel.dp(8), 0, panel.dp(8), 0);
        box.setOnCheckedChangeListener((button, value) -> Prefs.putBoolean(Prefs.KEY_TRAKT_SYNC, value));
        panel.body.addView(box);

        CheckBox list = new CheckBox(context);
        list.setText("Share the watchlist with Trakt");
        list.setTextColor(panel.primary);
        list.setButtonTintList(ColorStateList.valueOf(panel.accent));
        list.setChecked(Prefs.getBoolean(Prefs.KEY_TRAKT_WATCHLIST, true));
        list.setMinHeight(panel.dp(48));
        list.setPaddingRelative(panel.dp(8), 0, panel.dp(8), 0);
        list.setOnCheckedChangeListener((button, value) -> Prefs.putBoolean(Prefs.KEY_TRAKT_WATCHLIST, value));
        panel.body.addView(list);

        TextView note = panel.text("BodyMedium", panel.secondary);
        note.setText("A film is sent when you mark it watched, or log it, from its page. Adding a film to your "
                + "watchlist, or taking it off, is mirrored on Trakt the same way. Opening a film you already "
                + "watched or saved never changes Trakt, and unmarking a watch doesn’t remove it from Trakt.");
        note.setPadding(panel.dp(8), panel.dp(8), panel.dp(8), panel.dp(12));
        panel.body.addView(note);

        panel.body.addView(panel.action("Disconnect Trakt", false, () ->
                ModDialog.show(context, "Disconnect Trakt?",
                        "Films will stop syncing. Your Trakt history and watchlist stay as they are.",
                        "Disconnect", () -> {
                            TraktStore.Credentials current = TraktStore.get(context);
                            if (current != null) {
                                new Thread(() -> TraktClient.revoke(current.clientId, current.clientSecret,
                                        current.accessToken), "morphe-trakt-revoke").start();
                            }
                            TraktSync.reset(context);
                            panel.dialog.dismiss();
                        }, "Cancel", null)));
        panel.show(0);
    }

    /** Trakt credentials are opaque values; do not assume a fixed length or alphanumeric format. */
    private static boolean validCredential(String value) {
        if (value == null || value.isEmpty() || value.length() > 256) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            // Credentials are sent in HTTP headers, so accept visible ASCII only.
            if (c < 0x21 || c > 0x7e) return false;
        }
        return true;
    }

    private static EditText field(ThemedDialogPanel panel, String hint, boolean secret) {
        EditText field = panel.search(hint);
        field.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (secret
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        field.setContentDescription(hint);
        field.setSaveEnabled(false);
        android.widget.LinearLayout.LayoutParams lp =
                new android.widget.LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = panel.dp(8);
        field.setLayoutParams(lp);
        return field;
    }

    private static TextView status(ThemedDialogPanel panel) {
        TextView status = panel.text("BodyMedium", panel.secondary);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(panel.dp(8), panel.dp(8), panel.dp(8), panel.dp(8));
        return status;
    }

    private static void browse(Context context, String url) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
        }
    }
}
