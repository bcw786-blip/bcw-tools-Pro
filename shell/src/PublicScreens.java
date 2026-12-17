package __PACKAGE__;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Public app native screens (BCW Tools Pro): login, register, email code,
 * waiting for approval, forgot/reset, home, public chat, Message Admin
 * team, and the one-time optional location ask. Tools themselves stay in
 * the WebView bundle (opened from Home with the token injected).
 * Labels match the web screens so users hear the same words.
 */
public final class PublicScreens {
    private PublicScreens() {}

    private static final String CHANNEL_URL =
        "https://www.youtube.com/@blindcommunicationworld";

    // ---------- routing ----------
    static void saveUser(MainActivity act, JSONObject user) {
        if (user == null) return;
        ApiClient.putPref(act, "bcw_user_name", ApiClient.s(user, "name"));
        ApiClient.putPref(act, "bcw_user_email", ApiClient.s(user, "email"));
        ApiClient.putPref(act, "bcw_user_city", ApiClient.s(user, "userCity"));
    }
    private static String statusOf(JSONObject user) {
        String s = ApiClient.s(user, "status").toLowerCase(Locale.ENGLISH);
        if (s.equals("approved") || s.equals("active")) return "approved";
        if (s.equals("blocked") || s.equals("banned")) return "blocked";
        if (s.equals("unverified")) return "unverified";
        return "waiting";
    }
    /** Route after login/register/verify/me, exactly like the web app. */
    static void routeAfterAuth(final MainActivity act, JSONObject data) {
        JSONObject user = ApiClient.obj(data, "user");
        String token = ApiClient.s(data, "token");
        if (!token.isEmpty()) ApiClient.setToken(act, token);
        String announcement = ApiClient.s(data, "announcement");
        ApiClient.putPref(act, "bcw_announcement", announcement);
        saveUser(act, user);
        String status = statusOf(user);
        if (status.equals("approved")) {
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return home(act); }
            });
        } else if (status.equals("blocked")) {
            ApiClient.setToken(act, "");
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return login(act); }
            });
            act.announceCurrent(
                "Your account is blocked. Please contact Blind Communication World.");
        } else if (status.equals("unverified")) {
            String email = ApiClient.s(user, "email");
            if (!email.isEmpty()) ApiClient.putPref(act, "bcw_pending_email", email);
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return verify(act, ""); }
            });
        } else {
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return waiting(act); }
            });
        }
    }

    /** First main screen: remembered login check, or login. */
    public static Ui.Screen boot(final MainActivity act) {
        if (ApiClient.token(act).isEmpty()) return login(act);
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        screen.line("Loading, please wait");
        ApiClient.get(act, "/api/me", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (act.isCurrent(screen)) routeAfterAuth(act, data);
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (e.status == 401) {
                    ApiClient.setToken(act, "");
                    act.navReset(new Ui.Factory() {
                        public Ui.Screen create() { return login(act); }
                    });
                } else {
                    // Offline with a remembered login: offer retry instead
                    // of throwing the user back to typing a password.
                    Ui.Screen err = new Ui.Screen(act, "BCW Tools Pro");
                    err.line(e.getMessage());
                    err.button("Try again", new Ui.Action() {
                        public void run() {
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return boot(act); }
                            });
                        }
                    });
                    err.button("Go to log in", new Ui.Action() {
                        public void run() {
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return login(act); }
                            });
                        }
                    });
                    act.navResetScreen(err);
                }
            }
        });
        return screen;
    }

    // ---------- login / register / verify / waiting / forgot ----------
    public static Ui.Screen login(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Log in");
        screen.hint("Log in with your email or WhatsApp number and your password.");
        final EditText identifier = screen.field(
            "Email or WhatsApp number", Ui.INPUT_EMAIL);
        final EditText password = screen.field("Password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] loginBtn = new Button[1];
        loginBtn[0] = screen.button("Log in", new Ui.Action() {
            public void run() {
                final String id = identifier.getText().toString().trim();
                String pass = password.getText().toString();
                if (id.isEmpty() || pass.isEmpty()) {
                    screen.err("Email or WhatsApp number. Password.");
                    return;
                }
                if (id.contains("@")) ApiClient.putPref(act, "bcw_pending_email", id);
                JSONObject payload = ApiClient.withDevice(act,
                    ApiClient.body("identifier", id, "password", pass));
                screen.busy(loginBtn[0], true);
                screen.info("Logging in, please wait");
                ApiClient.postNoAuth(act, "/api/auth/login", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) { routeAfterAuth(act, data); }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(loginBtn[0], false);
                            if ("unverified".equals(e.extra("status"))) {
                                String email = e.extra("email");
                                if (!email.isEmpty()) {
                                    ApiClient.putPref(act, "bcw_pending_email", email);
                                }
                                final String msg = e.getMessage();
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() { return verify(act, msg); }
                                });
                            } else {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        screen.button("Forgot password", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return forgot(act); }
                });
            }
        });
        screen.button("No account yet? Register", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return register(act); }
                });
            }
        });
        return screen;
    }
    public static Ui.Screen register(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Register");
        final EditText name = screen.field("Full name", Ui.INPUT_TEXT);
        final EditText email = screen.field("Email", Ui.INPUT_EMAIL);
        final EditText whatsapp = screen.field(
            "WhatsApp number", Ui.INPUT_PHONE,
            "With country code, for example +92 then your number.");
        // Full-name change request: admin must approve before it changes.
        final android.widget.TextView nameStatus =
            Ui.lineText(act, "Name change: checking, please wait");
        screen.add(nameStatus);
        final EditText newName = screen.field("New full name", Ui.INPUT_TEXT,
            "Your name changes only after the admin approves your request.");
        screen.placeStatus();
        final Button[] nameBtn = new Button[1];
        nameBtn[0] = screen.button("Send name change request", new Ui.Action() {
            public void run() {
                final String value = newName.getText().toString().trim();
                if (value.length() < 2) {
                    screen.err("Write your new full name first.");
                    return;
                }
                screen.busy(nameBtn[0], true);
                ApiClient.post(act, "/api/me/name-change",
                    ApiClient.body("newName", value), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(nameBtn[0], false);
                            nameStatus.setText("Name change request: pending. "
                                + "Waiting for admin approval to become "
                                + value + ".");
                            screen.ok(ApiClient.s(data, "message"));
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(nameBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        ApiClient.get(act, "/api/me/name-change", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONObject req = ApiClient.obj(data, "request");
                String status = ApiClient.s(req, "status");
                if (status.isEmpty()) {
                    nameStatus.setText("Name change: no request sent.");
                } else if (status.equals("pending")) {
                    nameStatus.setText("Name change request: pending. "
                        + "Waiting for admin approval to become "
                        + ApiClient.s(req, "newName") + ".");
                } else if (status.equals("approved")) {
                    nameStatus.setText("Name change request: approved. "
                        + "Your name is now " + ApiClient.s(data, "currentName")
                        + ".");
                    ApiClient.putPref(act, "bcw_user_name",
                        ApiClient.s(data, "currentName"));
                } else {
                    nameStatus.setText("Name change request: rejected. "
                        + "Your name stays " + ApiClient.s(data, "currentName")
                        + ". You can send a new request.");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) {
                    nameStatus.setText("Name change: could not check now.");
                }
            }
        });
        final EditText city = screen.field("Your city (optional)", Ui.INPUT_TEXT);
        final EditText password = screen.field("Password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText password2 = screen.field(
            "Repeat password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Create account", new Ui.Action() {
            public void run() {
                String n = name.getText().toString().trim();
                final String em = email.getText().toString().trim();
                String wa = whatsapp.getText().toString().trim();
                String pass = password.getText().toString();
                if (n.isEmpty() || em.isEmpty() || wa.isEmpty() || pass.isEmpty()) {
                    screen.err("Full name. Email. WhatsApp number. Password.");
                    return;
                }
                if (pass.length() < 8) {
                    screen.err("Password must be at least 8 characters long. "
                        + "Please make it longer.");
                    password.requestFocus();
                    return;
                }
                if (!pass.equals(password2.getText().toString())) {
                    screen.err("The two passwords do not match. Please type them again.");
                    return;
                }
                JSONObject payload = ApiClient.withDevice(act, ApiClient.body(
                    "name", n, "email", em, "whatsapp", wa, "password", pass,
                    "city", city.getText().toString().trim()));
                screen.busy(btn[0], true);
                screen.info("Creating account, please wait");
                ApiClient.postNoAuth(act, "/api/auth/register", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            ApiClient.putPref(act, "bcw_pending_email", em);
                            String token = ApiClient.s(data, "token");
                            if (!token.isEmpty()) ApiClient.setToken(act, token);
                            saveUser(act, ApiClient.obj(data, "user"));
                            if (statusOf(ApiClient.obj(data, "user")).equals("approved")
                                    && !token.isEmpty()) {
                                routeAfterAuth(act, data);
                            } else {
                                final String msg = ApiClient.b(data, "emailSent")
                                    ? "" : ApiClient.s(data, "message");
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() { return verify(act, msg); }
                                });
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Already have an account? Log in", new Ui.Action() {
            public void run() {
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        return screen;
    }

    /** Code only + Verify + Send a new code. Nothing else asked again. */
    public static Ui.Screen verify(final MainActivity act, String initialMessage) {
        final Ui.Screen screen = new Ui.Screen(act, "Enter verification code");
        screen.line("We sent a code to your email. Enter the code, then tap Verify.");
        final EditText code = screen.field("Verification code", Ui.INPUT_NUMBER);
        screen.placeStatus();
        if (initialMessage != null && !initialMessage.isEmpty()) {
            screen.err(initialMessage);
        }
        final Button[] verifyBtn = new Button[1];
        verifyBtn[0] = screen.button("Verify", new Ui.Action() {
            public void run() {
                String value = code.getText().toString().trim();
                if (value.isEmpty()) {
                    screen.err("Verification code");
                    code.requestFocus();
                    return;
                }
                screen.busy(verifyBtn[0], true);
                screen.info("Checking code, please wait");
                JSONObject payload = ApiClient.body(
                    "email", ApiClient.pref(act, "bcw_pending_email"), "code", value);
                ApiClient.post(act, "/api/auth/verify", payload, new ApiClient.Callback() {
                    public void onOk(JSONObject data) { routeAfterAuth(act, data); }
                    public void onError(ApiClient.ApiException e) {
                        screen.busy(verifyBtn[0], false);
                        screen.err(e.getMessage());
                    }
                });
            }
        });
        final Button[] resendBtn = new Button[1];
        resendBtn[0] = screen.button("Send a new code", new Ui.Action() {
            public void run() {
                screen.busy(resendBtn[0], true);
                screen.info("Sending a new code, please wait");
                JSONObject payload = ApiClient.body(
                    "email", ApiClient.pref(act, "bcw_pending_email"));
                ApiClient.post(act, "/api/auth/resend", payload, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        screen.busy(resendBtn[0], false);
                        String msg = ApiClient.s(data, "message");
                        screen.ok(msg.isEmpty()
                            ? "A new 6-digit code was sent to your email." : msg);
                    }
                    public void onError(ApiClient.ApiException e) {
                        screen.busy(resendBtn[0], false);
                        screen.err(e.getMessage());
                    }
                });
            }
        });
        screen.button("Back to log in", new Ui.Action() {
            public void run() {
                ApiClient.setToken(act, "");
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        return screen;
    }

    public static Ui.Screen waiting(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Waiting for approval");
        screen.line("Your email is verified. Your account is waiting for approval. "
            + "This page checks automatically and will open the app as soon as "
            + "you are approved.");
        screen.placeStatus();
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] stopped = {false};
        final Runnable[] poll = new Runnable[1];
        final Ui.Action check = new Ui.Action() {
            public void run() { checkApproval(act, screen, stopped, false); }
        };
        poll[0] = new Runnable() {
            public void run() {
                if (stopped[0]) return;
                checkApproval(act, screen, stopped, true);
                handler.postDelayed(poll[0], 5000);
            }
        };
        screen.button("Check again", new Ui.Action() {
            public void run() {
                screen.info("Checking approval, please wait");
                check.run();
            }
        });
        screen.button("Log out", new Ui.Action() {
            public void run() {
                ApiClient.setToken(act, "");
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        screen.onHide = new Runnable() {
            public void run() {
                stopped[0] = true;
                handler.removeCallbacks(poll[0]);
            }
        };
        handler.postDelayed(poll[0], 5000);
        checkApproval(act, screen, stopped, true);
        return screen;
    }
    private static void checkApproval(final MainActivity act, final Ui.Screen screen,
                                      final boolean[] stopped, final boolean silent) {
        ApiClient.get(act, "/api/me", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (stopped[0] || !act.isCurrent(screen)) return;
                String status = statusOf(ApiClient.obj(data, "user"));
                if (status.equals("approved")) {
                    screen.announce("Approved. Opening BCW Tools Pro.");
                    routeAfterAuth(act, data);
                } else if (status.equals("blocked")) {
                    screen.err("Your account is blocked. "
                        + "Please contact Blind Communication World.");
                } else if (!silent) {
                    screen.info("Waiting for approval");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (stopped[0] || !act.isCurrent(screen)) return;
                if (e.status == 401) {
                    ApiClient.setToken(act, "");
                    act.navReset(new Ui.Factory() {
                        public Ui.Screen create() { return login(act); }
                    });
                } else if (!silent) {
                    screen.err(e.getMessage());
                }
            }
        });
    }

    public static Ui.Screen forgot(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Forgot password");
        screen.line("Enter your email. We will send a code to set a new password.");
        final EditText email = screen.field("Email", Ui.INPUT_EMAIL);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Send reset code", new Ui.Action() {
            public void run() {
                final String em = email.getText().toString().trim();
                if (em.isEmpty()) { screen.err("Email"); return; }
                ApiClient.putPref(act, "bcw_pending_email", em);
                screen.busy(btn[0], true);
                screen.info("Sending reset code, please wait");
                ApiClient.postNoAuth(act, "/api/auth/forgot",
                    ApiClient.body("email", em), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() { return reset(act); }
                            });
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen reset(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Set a new password");
        screen.line("Enter the code from your email and your new password.");
        final EditText code = screen.field("Verification code", Ui.INPUT_NUMBER);
        final EditText password = screen.field("New password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText password2 = screen.field("Repeat new password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Set new password", new Ui.Action() {
            public void run() {
                String value = code.getText().toString().trim();
                String pass = password.getText().toString();
                if (value.isEmpty() || pass.isEmpty()) {
                    screen.err("Verification code. New password.");
                    return;
                }
                if (pass.length() < 8) {
                    screen.err("Password must be at least 8 characters long. "
                        + "Please make it longer.");
                    return;
                }
                if (!pass.equals(password2.getText().toString())) {
                    screen.err("The two passwords do not match. Please type them again.");
                    return;
                }
                screen.busy(btn[0], true);
                screen.info("Setting new password, please wait");
                JSONObject payload = ApiClient.body(
                    "email", ApiClient.pref(act, "bcw_pending_email"),
                    "code", value, "password", pass);
                ApiClient.postNoAuth(act, "/api/auth/reset", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.announce("Password changed. "
                                + "Please log in with your new password.");
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return login(act); }
                            });
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        final Button[] resendBtn = new Button[1];
        resendBtn[0] = screen.button("Send a new code", new Ui.Action() {
            public void run() {
                screen.busy(resendBtn[0], true);
                ApiClient.postNoAuth(act, "/api/auth/forgot",
                    ApiClient.body("email", ApiClient.pref(act, "bcw_pending_email")),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(resendBtn[0], false);
                            screen.ok("A new reset code was sent to your email.");
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(resendBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- home ----------
    public static Ui.Screen home(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        String announcement = ApiClient.pref(act, "bcw_announcement");
        if (!announcement.isEmpty()) {
            screen.subheading("Announcement");
            screen.line(announcement);
        }
        screen.subheading("Chat");
        final Button chatBtn = screen.button("Chat", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return chatHub(act); }
                });
            }
        });
        final Ui.Action refreshChat = new Ui.Action() {
            public void run() {
                ApiClient.get(act, "/api/chat/summary", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            int n = ApiClient.i(data, "unreadAdminReplies");
                            if (act.isCurrent(screen)) {
                                chatBtn.setText(n > 0
                                    ? "Chat, " + n + " unread" : "Chat");
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            /* plain label offline */
                        }
                    });
            }
        };
        refreshChat.run();
        screen.onResume = new Runnable() {
            public void run() { refreshChat.run(); }
        };

        screen.subheading("Tools, 17 tools");
        screen.button("Document Reader. Read PDF, Word, Excel and text "
            + "documents page by page.", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return DocReader.intro(act); }
                });
            }
        });
        screen.button("Tools, 16 tools. Opens the tools screen.", new Ui.Action() {
            public void run() { act.openWebTools(); }
        });
        screen.hint("Notepad, file manager, calculator, audio and video editors, "
            + "and more. The tools screen also has the language selector for "
            + "English, Urdu, Arabic and Hindi.");

        screen.subheading("YouTube channel");
        screen.line("Blind Communication World, @blindcommunicationworld");
        screen.button("Subscribe to Blind Communication World", new Ui.Action() {
            public void run() { openExternal(act, CHANNEL_URL + "?sub_confirmation=1"); }
        });
        screen.subheading("Latest videos");
        final android.widget.LinearLayout videosBox =
            new android.widget.LinearLayout(act);
        videosBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(videosBox);
        final android.widget.TextView loading =
            Ui.lineText(act, "Loading, please wait");
        videosBox.addView(loading);
        ApiClient.get(act, "/api/videos", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                videosBox.removeAllViews();
                JSONArray videos = ApiClient.arr(data, "videos");
                if (videos.length() == 0) videos = ApiClient.arr(data, "items");
                if (videos.length() == 0) {
                    addVideoFallback(act, screen, videosBox);
                    return;
                }
                for (int idx = 0; idx < Math.min(10, videos.length()); idx++) {
                    JSONObject v = videos.optJSONObject(idx);
                    if (v == null) continue;
                    String title = ApiClient.s(v, "title");
                    if (title.isEmpty()) title = "Video";
                    String published = ApiClient.fmtDate(ApiClient.s(v, "publishedAt"));
                    String label = published.isEmpty() ? title : title + ", " + published;
                    String url = ApiClient.s(v, "url");
                    if (url.isEmpty()) {
                        String id = ApiClient.s(v, "id");
                        url = id.isEmpty() ? CHANNEL_URL + "/videos"
                            : "https://www.youtube.com/watch?v=" + id;
                    }
                    final String videoUrl = url;
                    Button btn = new Button(act);
                    btn.setText(label);
                    btn.setAllCaps(false);
                    btn.setTextSize(17);
                    btn.setGravity(android.view.Gravity.START
                        | android.view.Gravity.CENTER_VERTICAL);
                    btn.setMinHeight(Math.round(56
                        * act.getResources().getDisplayMetrics().density));
                    btn.setSoundEffectsEnabled(true);
                    btn.setOnClickListener(new View.OnClickListener() {
                        public void onClick(final View view) {
                            Ui.activate(view, new Ui.Action() {
                                public void run() {
                                    openExternal(act, videoUrl);
                                }
                            });
                        }
                    });
                    android.widget.LinearLayout.LayoutParams p =
                        new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                    p.topMargin = Math.round(10
                        * act.getResources().getDisplayMetrics().density);
                    videosBox.addView(btn, p);
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                videosBox.removeAllViews();
                addVideoFallback(act, screen, videosBox);
            }
        });

        screen.subheading("Account");
        screen.line("Version " + ApiClient.installedVersionName(act));
        screen.button(Changelog.BUTTON_LABEL, new Ui.Action() {
            public void run() { Changelog.open(act); }
        });
        String name = ApiClient.pref(act, "bcw_user_name");
        String email = ApiClient.pref(act, "bcw_user_email");
        if (!name.isEmpty() || !email.isEmpty()) {
            screen.line("Logged in as: " + name
                + (email.isEmpty() ? "" : ", " + email));
        }
        // Full-name change request: admin must approve before it changes.
        final android.widget.TextView nameStatus =
            Ui.lineText(act, "Name change: checking, please wait");
        screen.add(nameStatus);
        final EditText newName = screen.field("New full name", Ui.INPUT_TEXT,
            "Your name changes only after the admin approves your request.");
        screen.placeStatus();
        final Button[] nameBtn = new Button[1];
        nameBtn[0] = screen.button("Send name change request", new Ui.Action() {
            public void run() {
                final String value = newName.getText().toString().trim();
                if (value.length() < 2) {
                    screen.err("Write your new full name first.");
                    return;
                }
                screen.busy(nameBtn[0], true);
                ApiClient.post(act, "/api/me/name-change",
                    ApiClient.body("newName", value), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(nameBtn[0], false);
                            nameStatus.setText("Name change request: pending. "
                                + "Waiting for admin approval to become "
                                + value + ".");
                            screen.ok(ApiClient.s(data, "message"));
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(nameBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        ApiClient.get(act, "/api/me/name-change", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONObject req = ApiClient.obj(data, "request");
                String status = ApiClient.s(req, "status");
                if (status.isEmpty()) {
                    nameStatus.setText("Name change: no request sent.");
                } else if (status.equals("pending")) {
                    nameStatus.setText("Name change request: pending. "
                        + "Waiting for admin approval to become "
                        + ApiClient.s(req, "newName") + ".");
                } else if (status.equals("approved")) {
                    nameStatus.setText("Name change request: approved. "
                        + "Your name is now " + ApiClient.s(data, "currentName")
                        + ".");
                    ApiClient.putPref(act, "bcw_user_name",
                        ApiClient.s(data, "currentName"));
                } else {
                    nameStatus.setText("Name change request: rejected. "
                        + "Your name stays " + ApiClient.s(data, "currentName")
                        + ". You can send a new request.");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) {
                    nameStatus.setText("Name change: could not check now.");
                }
            }
        });
        final EditText city = screen.field("Your city (optional)", Ui.INPUT_TEXT);
        city.setText(ApiClient.pref(act, "bcw_user_city"));
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button("Save city", new Ui.Action() {
            public void run() {
                final String value = city.getText().toString().trim();
                screen.busy(saveBtn[0], true);
                ApiClient.post(act, "/api/me/city",
                    ApiClient.body("city", value), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(saveBtn[0], false);
                            ApiClient.putPref(act, "bcw_user_city", value);
                            screen.ok("City saved.");
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(saveBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Log out", new Ui.Action() {
            public void run() {
                ApiClient.setToken(act, "");
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
                act.announceCurrent("Logged out.");
            }
        });
        return screen;
    }
    private static void addVideoFallback(final MainActivity act, Ui.Screen screen,
                                         android.widget.LinearLayout box) {
        Button btn = new Button(act);
        btn.setText("Watch videos on YouTube");
        btn.setAllCaps(false);
        btn.setTextSize(17);
        btn.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        btn.setMinHeight(Math.round(56 * act.getResources().getDisplayMetrics().density));
        btn.setSoundEffectsEnabled(true);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Ui.activate(v, new Ui.Action() {
                    public void run() {
                        openExternal(act, CHANNEL_URL + "/videos");
                    }
                });
            }
        });
        box.addView(btn);
    }
    static void openExternal(MainActivity act, String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            act.announceCurrent("No app found to open this link.");
        }
    }

    // ---------- chat ----------
    public static Ui.Screen chatHub(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Chat");
        screen.hint("Talk with other members, or message the admin team privately.");
        screen.button("Public chat", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return publicChat(act); }
                });
            }
        });
        final Button adminBtn = screen.button("Message Admin team", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return adminThread(act); }
                });
            }
        });
        ApiClient.get(act, "/api/chat/summary", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                int n = ApiClient.i(data, "unreadAdminReplies");
                if (n > 0 && act.isCurrent(screen)) {
                    adminBtn.setText("Message Admin team, " + n + " unread");
                }
            }
            public void onError(ApiClient.ApiException e) { /* plain label */ }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen publicChat(MainActivity act) {
        return chatRoom(act, "Public chat",
            "All approved members can read and write here. "
                + "Your registration name is shown.",
            "No messages yet. Write the first message.",
            "Write a public message", "/api/chat/public", true);
    }
    public static Ui.Screen adminThread(MainActivity act) {
        return chatRoom(act, "Message Admin team",
            "Only you and the admin team can read this. Replies will appear here.",
            "No messages yet. Write to the admin team and their reply will appear here.",
            "Write a message to the admin team", "/api/chat/admin-thread", false);
    }

    /**
     * Shared chat room. Every message is ONE swipe stop:
     * "Name, date time Pakistan time: text" (own = "You, Name, ...").
     * Polling appends without moving focus; a polite announcement names
     * the sender. Muted users see the notice and cannot send publicly.
     */
    static Ui.Screen chatRoom(final MainActivity act, String title, String hint,
                              final String emptyText, String composeLabel,
                              final String path, final boolean publicRoom) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        screen.hint(hint);
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages", new Ui.Action() {
            public void run() { loadOlder(act, screen, path, publicRoom); }
        });
        olderBtn[0].setVisibility(View.GONE);
        final android.widget.TextView notice = Ui.lineText(act,
            "You are muted in public chat by the admin team. You cannot write "
                + "here, but you can still use Message Admin team.");
        notice.setVisibility(View.GONE);
        screen.add(notice);
        final EditText compose = screen.field(composeLabel, Ui.INPUT_MULTILINE,
            "Maximum 1000 characters.");
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send message", new Ui.Action() {
            public void run() {
                final String text = compose.getText().toString().trim();
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    compose.requestFocus();
                    return;
                }
                screen.busy(sendBtn[0], true);
                ApiClient.post(act, path, ApiClient.body("body", text),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            compose.setText("");
                            JSONObject msg = ApiClient.obj(data, "message");
                            if (msg.length() > 0) {
                                appendMessages(act, screen, notice, publicRoom,
                                    single(msg), false);
                            }
                            screen.ok("Message sent.");
                            if (compose.isEnabled()) {
                                screen.busy(sendBtn[0], false);
                                compose.requestFocus();
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.err(e.getMessage());
                            if ("chat_muted".equals(e.code) && publicRoom) {
                                setMuted(screen, notice, compose, sendBtn[0]);
                            } else {
                                screen.busy(sendBtn[0], false);
                            }
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });

        ChatState state = new ChatState();
        state.notice = notice;
        state.compose = compose;
        state.sendBtn = sendBtn[0];
        state.olderBtn = olderBtn[0];
        screenState.put(screen, state);

        screen.info("Loading, please wait");
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                appendMessages(act, screen, notice, publicRoom,
                    ApiClient.arr(data, "messages"), false);
                state.hasOlder = ApiClient.b(data, "hasOlder");
                olderBtn[0].setVisibility(state.hasOlder ? View.VISIBLE : View.GONE);
                if (ApiClient.b(data, "muted") && publicRoom) {
                    setMuted(screen, notice, compose, sendBtn[0]);
                }
                if (state.seen.isEmpty()) {
                    android.widget.TextView empty = Ui.lineText(act, emptyText);
                    state.emptyView = empty;
                    screen.insertAt(screen.root.indexOfChild(notice), empty);
                }
                screen.info("");
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) screen.err(e.getMessage());
            }
        });

        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                if (state.lastSeq > 0 && act.isCurrent(screen)) {
                    ApiClient.get(act, path + "?after=" + state.lastSeq, true,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (state.stopped || !act.isCurrent(screen)) return;
                                appendMessages(act, screen, notice, publicRoom,
                                    ApiClient.arr(data, "messages"), true);
                                if (ApiClient.b(data, "muted") && publicRoom) {
                                    setMuted(screen, notice, compose, sendBtn[0]);
                                }
                            }
                            public void onError(ApiClient.ApiException e) {
                                /* silent: next poll retries, focus never moves */
                            }
                        });
                }
                handler.postDelayed(poll[0], 8000);
            }
        };
        handler.postDelayed(poll[0], 8000);
        screen.onHide = new Runnable() {
            public void run() {
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                screenState.remove(screen);
            }
        };
        return screen;
    }

    static final class ChatState {
        final Set<String> seen = new HashSet<String>();
        long firstSeq = -1;
        long lastSeq = 0;
        boolean hasOlder;
        boolean stopped;
        View notice;
        View emptyView;
        View firstMessageView;
        EditText compose;
        Button sendBtn;
        Button olderBtn;
    }
    private static final java.util.Map<Ui.Screen, ChatState> screenState =
        new java.util.WeakHashMap<Ui.Screen, ChatState>();

    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }
    private static String messageLabel(JSONObject m, boolean publicRoom) {
        String who;
        if (publicRoom) {
            String name = ApiClient.s(m, "name");
            if (name.isEmpty()) name = "Member";
            who = ApiClient.b(m, "mine") ? "You, " + name : name;
        } else {
            who = "admin".equals(ApiClient.s(m, "senderType")) ? "Admin team" : "You";
        }
        return who + ", " + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
            + ": " + ApiClient.s(m, "body");
    }
    private static int appendMessages(MainActivity act, Ui.Screen screen, View notice,
                                      boolean publicRoom, JSONArray messages,
                                      boolean announceNew) {
        ChatState state = screenState.get(screen);
        if (state == null) return 0;
        int added = 0;
        String lastWho = "";
        for (int idx = 0; idx < messages.length(); idx++) {
            JSONObject m = messages.optJSONObject(idx);
            if (m == null) continue;
            String id = ApiClient.s(m, "id");
            if (!id.isEmpty() && state.seen.contains(id)) continue;
            if (!id.isEmpty()) state.seen.add(id);
            long seq = m.optLong("seq", 0);
            if (state.firstSeq < 0 || seq < state.firstSeq) state.firstSeq = seq;
            if (seq > state.lastSeq) state.lastSeq = seq;
            android.widget.TextView line = Ui.lineText(act, messageLabel(m, publicRoom));
            screen.insertAt(screen.root.indexOfChild(notice), line);
            if (state.firstMessageView == null) state.firstMessageView = line;
            lastWho = publicRoom
                ? (ApiClient.b(m, "mine") ? "You" : ApiClient.s(m, "name"))
                : ("admin".equals(ApiClient.s(m, "senderType")) ? "Admin team" : "You");
            added++;
        }
        if (added > 0) {
            if (state.emptyView != null) {
                screen.remove(state.emptyView);
                state.emptyView = null;
            }
            if (announceNew && !lastWho.isEmpty() && !"You".equals(lastWho)) {
                screen.announce("New message from " + lastWho);
            }
        }
        return added;
    }
    private static void loadOlder(final MainActivity act, final Ui.Screen screen,
                                  String path, final boolean publicRoom) {
        final ChatState state = screenState.get(screen);
        if (state == null || !state.hasOlder || state.firstSeq < 0) return;
        state.olderBtn.setEnabled(false);
        ApiClient.get(act, path + "?before=" + state.firstSeq, true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    state.olderBtn.setEnabled(true);
                    if (!act.isCurrent(screen)) return;
                    JSONArray messages = ApiClient.arr(data, "messages");
                    int added = 0;
                    // Insert in order before the current first message.
                    for (int idx = 0; idx < messages.length(); idx++) {
                        JSONObject m = messages.optJSONObject(idx);
                        if (m == null) continue;
                        String id = ApiClient.s(m, "id");
                        if (!id.isEmpty() && state.seen.contains(id)) continue;
                        if (!id.isEmpty()) state.seen.add(id);
                        long seq = m.optLong("seq", 0);
                        if (seq < state.firstSeq) state.firstSeq = seq;
                        android.widget.TextView line =
                            Ui.lineText(act, messageLabel(m, publicRoom));
                        int at = state.firstMessageView == null
                            ? screen.root.indexOfChild(state.notice)
                            : screen.root.indexOfChild(state.firstMessageView);
                        screen.insertAt(at, line);
                        if (added == 0) state.firstMessageView = line;
                        added++;
                    }
                    state.hasOlder = ApiClient.b(data, "hasOlder");
                    state.olderBtn.setVisibility(
                        state.hasOlder ? View.VISIBLE : View.GONE);
                    screen.announce(added + " older messages loaded.");
                }
                public void onError(ApiClient.ApiException e) {
                    state.olderBtn.setEnabled(true);
                    screen.err(e.getMessage());
                }
            });
    }
    private static void setMuted(Ui.Screen screen, View notice,
                                 EditText compose, Button sendBtn) {
        notice.setVisibility(View.VISIBLE);
        compose.setEnabled(false);
        sendBtn.setEnabled(false);
    }

    // ---------- one-time optional location ask ----------
    /**
     * Asked once on first open after this update (native flag, so existing
     * users are asked once too). Allow = exact city recorded; Not now =
     * app continues normally with the approximate connection city. The
     * decision is remembered; Permission Centre in the tools can change it.
     */
    public static Ui.Screen locationAsk(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Location (optional)");
        screen.line("Location (optional): if you allow it once, we will know "
            + "which city our members join from. You can say no and the app "
            + "will work normally.");
        screen.line("مقام (اختیاری): اگر آپ ایک بار اجازت دیں تو ہمیں معلوم ہوگا "
            + "کہ ہمارے ممبر کس شہر سے شامل ہوتے ہیں۔ آپ انکار بھی کر سکتے ہیں، "
            + "ایپ معمول کے مطابق چلتی رہے گی۔");
        screen.hint("Only your city is saved, never your exact address. "
            + "You can change this later in Permission Centre inside Tools.");
        screen.placeStatus();
        screen.button("Allow location", new Ui.Action() {
            public void run() {
                act.requestPermissions(new String[]{
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION"},
                    MainActivity.REQ_LOCATION);
            }
        });
        final Ui.Action decline = new Ui.Action() {
            public void run() {
                ApiClient.putPrefBool(act, "bcw_location_asked", true);
                ApiClient.putPref(act, "bcw_location_choice", "declined");
                act.continueBoot();
                act.announceCurrent("No problem. The app will work normally.");
            }
        };
        screen.button("Not now", decline);
        screen.onBack = new Runnable() {
            public void run() { decline.run(); }
        };
        return screen;
    }

    /** Android permission answer for the location ask. Never blocks. */
    public static void onLocationPermission(MainActivity act, boolean granted) {
        ApiClient.putPrefBool(act, "bcw_location_asked", true);
        if (!granted) {
            ApiClient.putPref(act, "bcw_location_choice", "declined");
            act.continueBoot();
            act.announceCurrent("No problem. The app will work normally.");
            return;
        }
        ApiClient.putPref(act, "bcw_location_choice", "granted");
        act.locationFetchStarted();
        act.continueBoot();
        act.announceCurrent("Thank you. Finding your city, please wait.");
        fetchLocation(act);
    }

    private static boolean hasLocationPermission(MainActivity act) {
        return act.checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")
                == PackageManager.PERMISSION_GRANTED
            || act.checkSelfPermission("android.permission.ACCESS_COARSE_LOCATION")
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Last known fix if fresh, else one single update (12s cap). */
    private static void fetchLocation(final MainActivity act) {
        if (!hasLocationPermission(act)) { act.locationSettled(""); return; }
        final LocationManager lm =
            (LocationManager) act.getSystemService(android.content.Context.LOCATION_SERVICE);
        if (lm == null) { act.locationSettled(""); return; }
        Location best = null;
        String[] providers = {LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
        for (String provider : providers) {
            try {
                Location loc = lm.getLastKnownLocation(provider);
                if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            } catch (Exception ignored) {}
        }
        long ageMs = best == null ? Long.MAX_VALUE
            : System.currentTimeMillis() - best.getTime();
        if (best != null && ageMs < 30 * 60 * 1000L) {
            saveLocation(act, best);
            return;
        }
        final Location fallback = best;
        final boolean[] done = {false};
        final Handler handler = new Handler(Looper.getMainLooper());
        final LocationListener listener = new LocationListener() {
            public void onLocationChanged(Location location) {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(this); } catch (Exception ignored) {}
                saveLocation(act, location);
            }
            public void onStatusChanged(String p, int s, Bundle e) {}
            public void onProviderEnabled(String p) {}
            public void onProviderDisabled(String p) {}
        };
        boolean requested = false;
        for (String provider : providers) {
            try {
                if (lm.isProviderEnabled(provider)) {
                    lm.requestLocationUpdates(provider, 0, 0, listener);
                    requested = true;
                    break;
                }
            } catch (Exception ignored) {}
        }
        if (!requested) {
            if (fallback != null) saveLocation(act, fallback);
            else act.locationSettled("");
            return;
        }
        handler.postDelayed(new Runnable() {
            public void run() {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(listener); } catch (Exception ignored) {}
                if (fallback != null) saveLocation(act, fallback);
                else act.locationSettled("");
            }
        }, 12000);
    }

    /** Round to 2dp (city level), reverse-geocode city, send to backend. */
    private static void saveLocation(final MainActivity act, Location location) {
        final double lat = Math.round(location.getLatitude() * 100.0) / 100.0;
        final double lng = Math.round(location.getLongitude() * 100.0) / 100.0;
        ApiClient.putPref(act, "bcw_gps_lat", String.valueOf(lat));
        ApiClient.putPref(act, "bcw_gps_lng", String.valueOf(lng));
        new Thread(new Runnable() {
            public void run() {
                String city = "";
                try {
                    Geocoder geocoder = new Geocoder(act, Locale.ENGLISH);
                    List<Address> addresses = geocoder.getFromLocation(lat, lng, 1);
                    if (addresses != null && !addresses.isEmpty()) {
                        Address a = addresses.get(0);
                        city = firstNonEmpty(a.getLocality(), a.getSubAdminArea(),
                            a.getAdminArea());
                    }
                } catch (Exception ignored) { /* city stays empty; coords kept */ }
                if (!city.isEmpty()) ApiClient.putPref(act, "bcw_gps_city", city);
                final String finalCity = city;
                // If logged in, save GPS city on the account too. The visit
                // record (sent by MainActivity) carries the same fields.
                if (!ApiClient.token(act).isEmpty()) {
                    try {
                        JSONObject payload = ApiClient.body(
                            "gpsCity", finalCity, "gpsLat", lat, "gpsLng", lng);
                        ApiClient.request(act, "POST", "/api/me/city", payload, true);
                    } catch (Exception ignored) {}
                }
                act.runOnUiThread(new Runnable() {
                    public void run() { act.locationSettled(finalCity); }
                });
            }
        }, "bcw-location").start();
    }
    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.isEmpty()) return v;
        return "";
    }
}
