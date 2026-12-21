package com.babyroom.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.widget.FrameLayout;
import android.widget.Switch;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Settings screen (Arabic or English, as chosen in the app). */
public class LoginActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private EditText url, user, pass, name, page, babyName, birth;
    private TextView status, info;
    private Button go;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!getIntent().getBooleanExtra("settings", false)) {
            // Not opened as settings: the first-run wizard (or the panel, once set up) takes over.
            startActivity(new Intent(this, Prefs.ready(this) ? MainActivity.class : SetupActivity.class));
            finish();
            return;
        }
        RoomService.start(this);
        BG = Prefs.color(this, 0);
        INK = Prefs.color(this, 1);
        TITLE = Prefs.color(this, 2);
        MUTED = Prefs.color(this, 3);

        CARD = cardColor(BG);
        View root = buildScreen();
        setContentView(root);
        h.post(refreshInfo);
        if (getIntent().getBooleanExtra("ha", false) && savedInstanceState == null) h.postDelayed(new Runnable() {
            public void run() { if (selSection == 0) paneScroll.smoothScrollTo(0, ((LinearLayout) secViews.get(0)).getChildAt(1).getTop()); }
        }, 400);
        if (previewAt != 0) {
            if (System.currentTimeMillis() - previewAt > 5 * 60000L) sessionOpen = false;
            previewAt = 0;
        }
        if (sessionOpen) {
            // Already unlocked: the screen was only rebuilt after a change (recreate).
        } else if (Kiosk.needsPin(this)) {
            root.setVisibility(View.INVISIBLE);
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            askPin(root);
        } else if (Prefs.pinBypass(this)) {
            sessionOpen = true;
            // Opened without the password once, after the reset from Home Assistant: choose a new one now.
            Prefs.setPinBypass(this, false);
            toast(tr("فُتحت الإعدادات بلا كلمة سر (من Home Assistant). اختر كلمة سر جديدة.",
                    "The settings opened without the password (reset from Home Assistant). Choose a new one."));
            setPin();
        } else {
            sessionOpen = true;
            if (!Prefs.hasPassword(this)) setPin();
        }
    }

    // ------------------------------------------------------------------ two-pane layout
    /** One part of a section: draws into its own card. */
    private interface Part { void build(LinearLayout card); }

    /** The section shown on the right (kept across recreate(), e.g. after a language change). */
    private static int selSection = 0;
    private final List<View> secViews = new ArrayList<View>();
    private final List<View> navItems = new ArrayList<View>();
    private final List<String> secTitles = new ArrayList<String>();
    private LinearLayout navList;
    private FrameLayout pane;
    private ScrollView paneScroll;
    private int navWidth;
    private TextView paneTitle;

    /** Sections on the left, the chosen one on the right, each in white cards (like a tablet settings app). */
    private View buildScreen() {
        boolean rtl = Prefs.rtl(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG);
        if (Build.VERSION.SDK_INT >= 17) root.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);

        // ---- left: title, web address, the list of sections
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.VERTICAL);
        nav.setPadding(dp(14), dp(16), dp(14), dp(16));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(tr("الإعدادات", "Settings"));
        t.setTextSize(26);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(INK);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView x = new TextView(this);
        x.setText("✕");
        x.setTextSize(22);
        x.setTextColor(INK);
        x.setGravity(Gravity.CENTER);
        x.setContentDescription(tr("إغلاق", "Close"));
        x.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(LoginActivity.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK));
                finish();
            }
        });
        head.addView(x, new LinearLayout.LayoutParams(dp(44), dp(44)));
        nav.addView(head);
        if (Prefs.webEnabled(this)) {
            TextView w = new TextView(this);
            w.setText("💻 " + webAddress());
            w.setTextSize(13);
            w.setTextColor(MUTED);
            w.setTextIsSelectable(true);
            if (Build.VERSION.SDK_INT >= 17) w.setTextDirection(View.TEXT_DIRECTION_LTR);
            w.setPadding(dp(4), 0, dp(4), dp(10));
            nav.addView(w);
        }
        navList = new LinearLayout(this);
        navList.setOrientation(LinearLayout.VERTICAL);
        nav.addView(navList);
        ScrollView navScroll = new ScrollView(this);
        navScroll.addView(nav);
        int w = getResources().getDisplayMetrics().widthPixels;
        navWidth = Math.max(dp(210), Math.min(dp(340), w * 32 / 100));
        root.addView(navScroll, new LinearLayout.LayoutParams(navWidth, -1));

        // ---- right: the section's title, a message line, its cards
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(8), dp(16), dp(18), 0);
        paneTitle = new TextView(this);
        paneTitle.setTextSize(22);
        paneTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        paneTitle.setTextColor(INK);
        paneTitle.setPadding(dp(4), dp(4), dp(4), dp(10));
        textSide(paneTitle);
        right.addView(paneTitle);
        status = new TextView(this);
        status.setTextSize(15);
        status.setTextColor(Color.rgb(0xC2, 0x18, 0x5B));
        status.setPadding(dp(4), 0, dp(4), dp(8));
        right.addView(status);
        paneScroll = new ScrollView(this);
        pane = new FrameLayout(this);
        pane.setPadding(0, 0, 0, dp(24));
        paneScroll.addView(pane);
        right.addView(paneScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(right, new LinearLayout.LayoutParams(0, -1, 1));

        // ---- the sections (all built now, so every field exists for "Save")
        addSection("🏠", 0xFF4F7CC9, "Home Assistant", tr("العنوان، الدخول، اسم الجهاز", "Address, sign-in, device name"), new Part() {
            public void build(LinearLayout l) { accountSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { haSettings(l); }
        });
        addSection("👶", 0xFFE0709E, tr("الطفل والكيانات", "Baby & entities"), tr("الاسم، الميلاد، الحساسات", "Name, birth date, sensors"), new Part() {
            public void build(LinearLayout l) { photoSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) {
                entitySettings(l);
                go2(l);
            }
        }, new Part() {
            public void build(LinearLayout l) { extrasSettings(l); }
        });
        addSection("🖥️", 0xFF3E9E8A, tr("الشاشة", "Screen"), tr("ما يظهر، شاشة التوقف", "What shows, screensaver"), new Part() {
            public void build(LinearLayout l) { displaySettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { nightSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { dateSettings(l); }
        });
        addSection("👂", 0xFF8C6BD1, tr("كاشف البكاء", "Cry detector"), tr("يستمع للغرفة ويخبر HA", "Listens and tells HA"), new Part() {
            public void build(LinearLayout l) { crySettings(l); }
        });
        addSection("🎨", 0xFFE08A3C, tr("اللغة والمظهر", "Language & look"), tr("اللغة، الثيم، وحدات القياس", "Language, theme, units"), new Part() {
            public void build(LinearLayout l) { languageSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { themeSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { unitSettings(l); }
        });
        addSection("🔒", 0xFFC0544A, tr("كلمة السر والقفل", "Password & lock"), tr("كلمة سر التطبيق، وضع القفل", "App password, lock mode"), new Part() {
            public void build(LinearLayout l) { passwordAndWeb(l); }
        }, new Part() {
            public void build(LinearLayout l) { kioskSettings(l); }
        });
        addSection("🔌", 0xFF3B8FB8, tr("الاتصال", "Connection"), tr("صفحة الويب، تشفير ESPHome", "Web page, ESPHome encryption"), new Part() {
            public void build(LinearLayout l) { webSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { encryptionSettings(l); }
        });
        addSection("📱", 0xFF6B7A8F, tr("الجهاز", "Device"), tr("الحالة، البطارية، الأذونات", "Status, battery, permissions"), new Part() {
            public void build(LinearLayout l) { deviceSettings(l); }
        });
        addSection("💾", 0xFF5B8C5A, tr("النسخ الاحتياطي", "Backup"), tr("حفظ الإعدادات واستعادتها", "Save and restore the settings"), new Part() {
            public void build(LinearLayout l) { backupSettings(l); }
        });
        addSection("ℹ️", 0xFFC2557F, tr("حول التطبيق", "About"), tr("الإصدار والتحديثات", "Version and updates"), new Part() {
            public void build(LinearLayout l) { updateSettings(l); }
        }, new Part() {
            public void build(LinearLayout l) { aboutSettings(l); }
        });
        updSub = lastSub;
        Updater.listener = showUpdate;
        showUpdate.run();
        Updater.checkDaily(this);
        showSection(Math.min(selSection, secViews.size() - 1));
        return root;
    }

    /** Titles follow the app's language, even when they start with a Latin letter ("Home Assistant", or the info sign). */
    private void textSide(TextView t) {
        if (Build.VERSION.SDK_INT >= 17) t.setTextDirection(Prefs.rtl(this) ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR);
    }

    private void addSection(String emoji, int color, String title, String sub, Part... parts) {
        final int idx = secViews.size();
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);
        for (Part p : parts) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(round(CARD, dp(18)));
            card.setPadding(dp(18), dp(10), dp(18), dp(14));
            p.build(card);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(12);
            sec.addView(card, lp);
        }
        secViews.add(sec);
        secTitles.add(emoji + "  " + title);

        LinearLayout item = new LinearLayout(this);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(10), dp(9), dp(10), dp(9));
        TextView ic = new TextView(this);
        ic.setText(emoji);
        ic.setTextSize(18);
        ic.setGravity(Gravity.CENTER);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        ic.setBackground(dot);
        item.addView(ic, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, dp(4), 0);
        TextView a = new TextView(this);
        a.setText(title);
        a.setTextSize(16);
        a.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        a.setTextColor(INK);
        textSide(a);
        tx.addView(a);
        TextView b = new TextView(this);
        b.setText(sub);
        b.setTextSize(12);
        b.setTextColor(MUTED);
        lastSub = b;
        tx.addView(b);
        item.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        item.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSection(idx); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(2);
        navList.addView(item, lp);
        navItems.add(item);
    }

    private void showSection(int i) {
        selSection = i;
        pane.removeAllViews();
        int avail = getResources().getDisplayMetrics().widthPixels - navWidth - dp(26);
        pane.addView(secViews.get(i), new FrameLayout.LayoutParams(Math.min(avail, dp(600)), -2, Gravity.START));
        paneTitle.setText(secTitles.get(i));
        status.setText("");
        for (int k = 0; k < navItems.size(); k++)
            navItems.get(k).setBackground(k == i ? round(withAlpha(TITLE, 0x26), dp(16)) : null);
        paneScroll.scrollTo(0, 0);
    }

    /** Address, sign-in, device name and page. */
    private void accountSettings(LinearLayout l) {
        url = field(l, tr("عنوان Home Assistant", "Home Assistant address"), Prefs.baseUrl(this), InputType.TYPE_TEXT_VARIATION_URI);
        user = field(l, tr("اسم المستخدم", "Username"), "", InputType.TYPE_TEXT_VARIATION_NORMAL);
        pass = field(l, tr("كلمة المرور", "Password"), "", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        name = field(l, tr("اسم الجهاز في Home Assistant (بالإنجليزية)", "Device name in Home Assistant (English letters)"), Prefs.deviceName(this), InputType.TYPE_TEXT_VARIATION_NORMAL);
        page = field(l, tr("الصفحة المعروضة (اتركها فارغة = لوحة طفلي المدمجة في التطبيق)", "Page to show (leave empty = the baby's panel built into the app)"),
                Prefs.builtInPage(this) ? "" : Prefs.page(this), InputType.TYPE_TEXT_VARIATION_URI);
        go = button(l, Prefs.loggedIn(this) ? tr("حفظ وفتح اللوحة", "Save and open the panel") : tr("دخول", "Sign in"), new View.OnClickListener() {
            public void onClick(View v) { submit(); }
        });
        style(go, true);
        if (Prefs.loggedIn(this)) {
            text(l, tr("اترك كلمة المرور فارغة للإبقاء على الدخول الحالي.", "Leave the password empty to keep the current sign-in."), 13).setTextColor(MUTED);
            button(l, tr("تسجيل خروج", "Sign out"), new View.OnClickListener() {
                public void onClick(View v) {
                    Prefs.setAuth(LoginActivity.this, "");
                    startActivity(new Intent(LoginActivity.this, SetupActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    finish();
                }
            });
        }
        button(l, tr("إعادة معالج الإعداد", "Run the setup wizard again"), new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(LoginActivity.this, SetupActivity.class)); finish(); }
        });
    }

    // ------------------------------------------------------------------ setting Home Assistant up
    private TextView haText;
    private boolean haBusy;

    private void haSettings(LinearLayout l) {
        section(l, tr("إعداد Home Assistant بضغطة", "Set up Home Assistant in one tap"));
        text(l, tr("ينشئ التطبيق ما يحتاجه في Home Assistant بنفسه، بلا نسخ ملفات ولا إعادة تشغيل. ما هو موجود يبقى كما هو.",
                "The app creates what it needs in Home Assistant by itself, with no files to copy and no restart. What is already there is kept."), 14);
        button(l, tr("📒 إنشاء السجلات (الرضاعة والحفاض، اللقاحات، الوزن والطول)", "📒 Create the logs (feeding and diapers, vaccines, weight and height)"), new View.OnClickListener() {
            public void onClick(View v) { haRun(null, false, null); }
        });
        button(l, tr("🔔 إضافة تنبيه البكاء وحرارة البطارية", "🔔 Add the crying and hot battery alerts"), new View.OnClickListener() {
            public void onClick(View v) { haRun(null, true, null); }
        });
        haText = text(l, "", 15);
        haText.setVisibility(View.GONE);
        text(l, tr("يحتاج حساب مدير في Home Assistant. إن كان حساب اللوحة عادياً، يطلب التطبيق دخول المدير لهذه المرة فقط ولا يحفظه.",
                "Needs an admin account in Home Assistant. If the panel's account is an ordinary one, the app asks for the admin's sign-in for this time only and does not keep it."), 13)
                .setTextColor(MUTED);
    }

    private void haSay(String s) {
        haText.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
        haText.setText(s);
    }

    /** @param admin {user, password} for this time only, or null = the panel's own sign-in; phone: null = ask which one. */
    private void haRun(final String[] admin, final boolean alerts, final String phone) {
        if (haBusy) return;
        if (!Prefs.loggedIn(this)) { haSay("⚠️ " + tr("سجّل الدخول إلى Home Assistant أولاً", "Sign in to Home Assistant first")); return; }
        haBusy = true;
        haSay(tr("⏳ لحظة…", "⏳ One moment…"));
        final String origin = Prefs.origin(Prefs.baseUrl(this)), slug = Prefs.slug(Prefs.deviceName(this)).replace('-', '_');
        new Thread(new Runnable() {
            public void run() {
                String msg, auth = null;
                boolean ask = false;
                List<String> phones = null;
                try {
                    if (admin != null) auth = HaAuth.login(origin, admin[0], admin[1]);
                    String token = auth == null ? HaAuth.accessToken(LoginActivity.this) : new JSONObject(auth).getString("access_token");
                    if (!alerts) {
                        msg = HaSetup.createLogs(origin, token) > 0
                                ? tr("✓ أُنشئت السجلات. يمكنك التسجيل من اللوحة الآن", "✓ The logs were created. You can use them on the panel now")
                                : tr("✓ السجلات موجودة من قبل", "✓ The logs are already there");
                    } else if (phone == null) {
                        phones = HaSetup.phones(origin, token);
                        msg = "";
                    } else {
                        msg = HaSetup.createAlerts(origin, token, slug, phone);
                    }
                } catch (HaSetup.NeedAdmin e) {
                    ask = true;
                    msg = admin == null ? "" : "⚠️ " + e.getMessage();
                } catch (HaAuth.AuthException e) {
                    msg = "⚠️ " + e.getMessage();
                } catch (Exception e) {
                    msg = "⚠️ " + tr("تعذّر الاتصال بـ Home Assistant", "Could not reach Home Assistant");
                } finally {
                    if (auth != null) HaSetup.revoke(origin, auth);
                }
                final String fMsg = msg;
                final boolean fAsk = ask;
                final List<String> fPhones = phones;
                h.post(new Runnable() {
                    public void run() {
                        haBusy = false;
                        if (isFinishing()) return;
                        haSay(fMsg);
                        if (fAsk) askAdmin(alerts, phone);
                        else if (fPhones != null) askPhone(admin, fPhones);
                    }
                });
            }
        }).start();
    }

    private void askAdmin(final boolean alerts, final String phone) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), 0);
        final EditText u = field(box, tr("اسم المستخدم", "Username"), "", InputType.TYPE_TEXT_VARIATION_NORMAL);
        final EditText p = field(box, tr("كلمة المرور", "Password"), "", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new Dlg().setTitle(tr("دخول المدير", "Admin sign-in"))
                .setMessage(tr("حساب اللوحة ليس مديراً. اكتب حساب مدير في Home Assistant؛ يُستعمل الآن فقط ولا يُحفظ.",
                        "The panel's account is not an admin. Enter an admin account of Home Assistant; it is used now only and not kept."))
                .setView(box)
                .setPositiveButton(tr("متابعة", "Continue"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        haRun(new String[]{u.getText().toString().trim(), p.getText().toString()}, alerts, phone);
                    }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null).show();
    }

    /** Where the alert should ring: a phone with the Home Assistant app, or only inside Home Assistant. */
    private void askPhone(final String[] admin, final List<String> phones) {
        final String[] names = new String[phones.size() + 1];
        for (int i = 0; i < phones.size(); i++) names[i] = "📱 " + phones.get(i).substring("mobile_app_".length()).replace('_', ' ');
        names[phones.size()] = tr("داخل Home Assistant فقط", "Only inside Home Assistant");
        new Dlg().setTitle(tr("أين يصل التنبيه؟", "Where should the alert go?"))
                .setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { haRun(admin, true, w < phones.size() ? phones.get(w) : ""); }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null).show();
    }

    // ------------------------------------------------------------------ night mode by the clock
    private void nightSettings(LinearLayout l) {
        section(l, tr("🌙 وضع الليل", "🌙 Night mode"));
        check(l, tr("شاشة سوداء تلقائياً في الليل", "Black screen at night, automatically"), Prefs.nightAuto(this), new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.sp(LoginActivity.this).edit().putBoolean("night_auto", on).remove("night_last").apply();
                nightChanged();
            }
        });
        nightTime(l, tr("تبدأ الساعة", "Starts at"), true);
        nightTime(l, tr("تنتهي الساعة", "Ends at"), false);
        text(l, tr("يعمل على هذا الجهاز حتى لو انقطع Home Assistant. لمسة على الشاشة السوداء تُظهر اللوحة 30 ثانية.",
                "Works on this device even when Home Assistant is offline. A tap on the black screen shows the panel for 30 seconds."), 13).setTextColor(MUTED);
    }

    private void nightTime(LinearLayout l, String label, final boolean from) {
        final TextView[] v = new TextView[1];
        final Runnable show = new Runnable() {
            public void run() {
                int m = from ? Prefs.nightFrom(LoginActivity.this) : Prefs.nightTo(LoginActivity.this);
                v[0].setText(String.format(Locale.US, "%02d:%02d", m / 60, m % 60));
            }
        };
        v[0] = valueRow(l, label, new View.OnClickListener() {
            public void onClick(View x) {
                int m = from ? Prefs.nightFrom(LoginActivity.this) : Prefs.nightTo(LoginActivity.this);
                new android.app.TimePickerDialog(LoginActivity.this, new android.app.TimePickerDialog.OnTimeSetListener() {
                    public void onTimeSet(android.widget.TimePicker p, int hour, int min) {
                        Prefs.sp(LoginActivity.this).edit().putInt(from ? "night_from" : "night_to", hour * 60 + min).apply();
                        show.run();
                        nightChanged();
                    }
                }, m / 60, m % 60, true).show();
            }
        });
        show.run();
    }

    private void nightChanged() {
        if (RoomService.instance != null) RoomService.instance.nightClock();
    }

    /** The baby's name and birth date are saved with the same button as the address. */
    private void go2(LinearLayout l) {
        style(button(l, tr("حفظ وفتح اللوحة", "Save and open the panel"), new View.OnClickListener() {
            public void onClick(View v) { submit(); }
        }), true);
    }

    /** Status of the service, battery and permissions. */
    private void deviceSettings(LinearLayout l) {
        info = text(l, "", 14);
        info.setLineSpacing(dp(3), 1f);
        button(l, tr("إيقاف تحسين البطارية لهذا التطبيق", "Turn off battery optimization for this app"), new View.OnClickListener() {
            public void onClick(View v) { askBatteryExemption(); }
        });
        if (Compat.needsOverlayPermission()) {
            button(l, tr("السماح بالظهور فوق التطبيقات (لتفتح اللوحة وحدها بعد التشغيل وعند حمل الهاتف)",
                    "Allow display over other apps (so the panel opens by itself after a restart and when picked up)"), new View.OnClickListener() {
                public void onClick(View v) { Compat.requestOverlayPermission(LoginActivity.this); }
            });
        }
        button(l, tr("فتح إعدادات أندرويد", "Open Android settings"), new View.OnClickListener() {
            public void onClick(View v) {
                if (Kiosk.active(LoginActivity.this)) { status.setText(tr("الهاتف مقفل: استعمل \"خروج مؤقت إلى أندرويد\" في قسم كلمة السر والقفل", "The phone is locked: use \"Leave to Android for a while\" in Password & lock")); return; }
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
    }

    // ------------------------------------------------------------------ updates and about
    private TextView lastSub, updSub, updText, updNotes;
    private Button updGo;

    private void updateSettings(LinearLayout l) {
        section(l, tr("التحديثات", "Updates"));
        updText = text(l, "", 16);
        updNotes = text(l, "", 14);
        updNotes.setLineSpacing(dp(3), 1f);
        updGo = button(l, "", new View.OnClickListener() {
            public void onClick(View v) {
                if (Updater.state == Updater.AVAILABLE || Updater.state == Updater.INSTALLING) startUpdate();
                else Updater.check(LoginActivity.this, true);
            }
        });
        check(l, tr("البحث عن تحديث تلقائياً", "Look for updates automatically"), Updater.auto(this), new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) { Updater.setAuto(LoginActivity.this, on); }
        });
        text(l, tr("يسأل GitHub مرة في اليوم على الأكثر، عند فتح الإعدادات. لا يُنزَّل شيء قبل أن تضغط، وتبقى إعداداتك كما هي بعد التحديث.",
                "Asks GitHub at most once a day, when the settings open. Nothing is downloaded until you tap, and your settings stay as they are after the update."), 13)
                .setTextColor(MUTED);
    }

    /** Draws the state of the updater; it calls this after every change. */
    private final Runnable showUpdate = new Runnable() {
        public void run() {
            int st = Updater.state;
            boolean found = st >= Updater.AVAILABLE && Updater.release != null;
            String now = tr("الإصدار الحالي: ", "Installed version: ") + BuildConfig.VERSION_NAME;
            String line = "";
            if (st == Updater.CHECKING) line = tr("جارٍ البحث…", "Checking…");
            else if (st == Updater.CURRENT) line = tr("✓ لديك أحدث إصدار", "✓ You have the latest version");
            else if (st == Updater.AVAILABLE) line = tr("🎁 يتوفر إصدار جديد: ", "🎁 A new version is available: ") + Updater.release.version;
            else if (st == Updater.DOWNLOADING) line = tr("جارٍ التنزيل… ", "Downloading… ") + Updater.percent + "%";
            else if (st == Updater.INSTALLING) line = tr("جارٍ التثبيت. وافق إن سألك أندرويد، ثم تفتح اللوحة وحدها.", "Installing. Agree if Android asks; the panel then opens by itself.");
            if (Updater.error.length() > 0) line += (line.length() > 0 ? "\n" : "") + "⚠️ " + Updater.error;
            updText.setText(line.length() > 0 ? now + "\n" + line : now);
            boolean notes = found && Updater.release.notes.length() > 0;
            updNotes.setVisibility(notes ? View.VISIBLE : View.GONE);
            if (notes) updNotes.setText(tr("الجديد:", "What's new:") + "\n" + Updater.release.notes);
            boolean wait = st == Updater.CHECKING || st == Updater.DOWNLOADING;
            updGo.setEnabled(!wait);
            updGo.setAlpha(wait ? .5f : 1f);
            updGo.setText(found ? tr("⬇️ تنزيل وتثبيت", "⬇️ Download and install") : tr("🔄 البحث عن تحديث", "🔄 Check for updates"));
            style(updGo, found);
            updSub.setText(st == Updater.AVAILABLE ? tr("🎁 يتوفر إصدار جديد: ", "🎁 A new version is available: ") + Updater.release.version : tr("الإصدار والتحديثات", "Version and updates"));
        }
    };

    private void startUpdate() {
        if (Updater.release == null) return;
        if (Updater.release.url.length() == 0) { openLink(Updater.RELEASES); return; }
        if (Updater.mayInstall(this)) { Updater.install(this); return; }
        confirm(tr("يحتاج أندرويد إذنك مرة واحدة ليثبّت التطبيق تحديثاته. فعّل \"السماح من هذا المصدر\" في الشاشة التالية، ثم ارجع واضغط زر التثبيت مرة أخرى.",
                "Android needs your permission once so the app can install its updates. Turn on \"Allow from this source\" on the next screen, then come back and tap the install button again."), new Runnable() {
            public void run() {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    openLink(Updater.RELEASES);
                }
            }
        });
    }

    private void aboutSettings(LinearLayout l) {
        section(l, tr("غرفة طفلي", "Baby's Room"));
        text(l, tr("لوحة لغرفة الطفل تعمل مع Home Assistant: أصوات النوم، والضوء، والحرارة والرطوبة، والرضاعة والحفاض، والوزن واللقاحات، وكاشف البكاء.",
                "A panel for the baby's room that works with Home Assistant: sleep sounds, light, temperature and humidity, feeding and diapers, weight and vaccines, and a cry detector."), 15)
                .setLineSpacing(dp(3), 1f);
        text(l, tr("الإصدار ", "Version ") + BuildConfig.VERSION_NAME + "  ·  "
                + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date(BuildConfig.BUILD_TIME)), 14).setTextColor(MUTED);
        section(l, tr("خصوصيتك", "Your privacy"));
        text(l, tr("لا يجمع التطبيق بيانات عنك أو عن طفلك. يتصل بـ Home Assistant في بيتك، وبـ GitHub للتحديثات فقط. وصوت الغرفة يُحلَّل على الجهاز ولا يُسجَّل.",
                "The app collects no data about you or your baby. It talks to your own Home Assistant, and to GitHub only for updates. The room's sound is analysed on the device and never recorded."), 14)
                .setLineSpacing(dp(3), 1f);
        section(l, tr("المشروع", "The project"));
        text(l, tr("مجاني ومفتوح المصدر برخصة MIT. التسجيلات المرفقة ملكية عامة.", "Free and open source under the MIT license. The bundled recordings are in the public domain."), 14);
        link(l, tr("📖 صفحة المشروع والشرح", "📖 Project page and guide"), Updater.PROJECT);
        link(l, tr("🐞 الإبلاغ عن مشكلة أو اقتراح", "🐞 Report a problem or suggest something"), Updater.PROJECT + "/issues");
        link(l, tr("🗒️ الجديد في كل إصدار", "🗒️ What changed in each version"), Updater.PROJECT + "/releases");
        TextView a = text(l, Updater.PROJECT.substring(8), 13);
        a.setTextColor(MUTED);
        a.setTextIsSelectable(true);
        if (Build.VERSION.SDK_INT >= 17) a.setTextDirection(View.TEXT_DIRECTION_LTR);
    }

    private void link(LinearLayout l, String label, final String address) {
        button(l, label, new View.OnClickListener() {
            public void onClick(View v) { openLink(address); }
        });
    }

    /** Opens the browser; on a locked phone, or one without a browser, shows the address instead. */
    private void openLink(String address) {
        if (!Kiosk.inLockTask(this)) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
                return;
            } catch (Exception ignored) {}
        }
        status.setText(tr("افتح هذا العنوان على هاتف أو حاسوب آخر: ", "Open this address on another phone or computer: ") + address.substring(8));
    }

    // ------------------------------------------------------------------ backup
    private static final int REQ_SAVE = 41, REQ_OPEN = 42, REQ_PHOTO = 43;
    private android.widget.ImageView photoView;
    private View photoDel;

    private void photoSettings(LinearLayout l) {
        section(l, tr("🖼️ صورة الطفل", "🖼️ Baby photo"));
        photoView = new android.widget.ImageView(this);
        photoView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(110), dp(110));
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(6);
        l.addView(photoView, lp);
        button(l, tr("📷 اختيار صورة", "📷 Choose a photo"), new View.OnClickListener() {
            public void onClick(View v) { pickFile(BabyPhoto.openIntent(), REQ_PHOTO); }
        });
        photoDel = button(l, tr("🗑 إزالة الصورة", "🗑 Remove the photo"), new View.OnClickListener() {
            public void onClick(View v) {
                BabyPhoto.remove(LoginActivity.this);
                showPhoto();
                layoutChanged();
            }
        });
        text(l, tr("صورة عادية أو متحركة (GIF). تظهر على بطاقة الطفل وفي شاشة التوقف «صورة الطفل»، وتُحفظ على هذا الجهاز فقط.", "A still or an animated (GIF) picture. It shows on the baby card and on the Baby Photo screensaver, and stays on this device only."), 13).setTextColor(MUTED);
        showPhoto();
    }

    private void showPhoto() {
        android.graphics.Bitmap b = BabyPhoto.version(this) == 0 ? null : BabyPhoto.thumb(this, dp(110));
        photoView.setImageBitmap(b);
        photoView.setVisibility(b == null ? View.GONE : View.VISIBLE);
        photoDel.setVisibility(BabyPhoto.version(this) == 0 ? View.GONE : View.VISIBLE);
    }

    private void savePhoto(final Uri uri) {
        status.setText(tr("⏳ لحظة…", "⏳ One moment…"));
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new java.io.IOException();
                    try { BabyPhoto.save(LoginActivity.this, in, -1); } finally { in.close(); }
                } catch (BabyPhoto.Bad e) {
                    err = e.getMessage();
                } catch (Exception e) {
                    err = tr("تعذّرت قراءة الملف", "Could not read the file");
                }
                final String fErr = err;
                h.post(new Runnable() {
                    public void run() {
                        if (fErr == null) layoutChanged();
                        if (isFinishing()) return;
                        status.setText(fErr == null ? "" : fErr);
                        if (fErr != null) return;
                        showPhoto();
                        toast(tr("حُفظت الصورة ✓", "Photo saved ✓"));
                    }
                });
            }
        }).start();
    }

    private void backupSettings(LinearLayout l) {
        section(l, tr("حفظ نسخة", "Save a backup"));
        text(l, tr("ملف صغير فيه إعدادات التطبيق: الطفل، والكيانات، وما يظهر على الشاشة، والثيم، واللغة، والوحدات، وكاشف البكاء.",
                "A small file with the app's settings: the baby, the entities, what shows on the screen, the theme, the language, the units and the cry detector."), 14);
        style(button(l, tr("💾 حفظ نسخة احتياطية", "💾 Save a backup"), new View.OnClickListener() {
            public void onClick(View v) { pickFile(Backup.saveIntent(), REQ_SAVE); }
        }), true);
        section(l, tr("استعادة نسخة", "Restore a backup"));
        button(l, tr("📂 اختيار ملف النسخة", "📂 Choose the backup file"), new View.OnClickListener() {
            public void onClick(View v) { pickFile(Backup.openIntent(), REQ_OPEN); }
        });
        text(l, tr("لا يشمل الملف: الدخول إلى Home Assistant، وكلمة سر التطبيق، ومفتاح تشفير ESPHome، وصورة الطفل، وملفات الأصوات التي أضفتها. أما سجل الرضاعة والوزن واللقاحات فمحفوظ في Home Assistant نفسه.",
                "Not in the file: the Home Assistant sign-in, the app password, the ESPHome encryption key, the baby photo and the sound files you added. The feeding log, weight and vaccines are kept in Home Assistant itself."), 13)
                .setTextColor(MUTED);
    }

    private void pickFile(Intent i, int req) {
        if (Kiosk.inLockTask(this)) {
            status.setText(tr("الهاتف مقفل: استعمل صفحة الويب لهذا، أو \"خروج مؤقت إلى أندرويد\" في قسم كلمة السر والقفل",
                    "The phone is locked: do this on the web page, or \"Leave to Android for a while\" in Password & lock"));
            return;
        }
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            status.setText(tr("لا يوجد تطبيق ملفات على هذا الجهاز. استعمل صفحة الويب لهذا", "This device has no files app. Do this on the web page"));
        }
    }

    @Override
    protected void onActivityResult(final int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null || (req != REQ_SAVE && req != REQ_OPEN && req != REQ_PHOTO)) return;
        if (!sessionOpen) { toast(tr("أُغلقت الإعدادات. افتحها وحاول مرة أخرى", "The settings were closed. Open them and try again")); return; }
        final Uri uri = data.getData();
        if (req == REQ_PHOTO) { savePhoto(uri); return; }
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                org.json.JSONObject read = null;
                try {
                    if (req == REQ_SAVE) Backup.write(LoginActivity.this, uri);
                    else read = Backup.read(LoginActivity.this, uri);
                } catch (Backup.Bad e) {
                    err = e.getMessage();
                } catch (Exception e) {
                    err = req == REQ_SAVE ? tr("تعذّر حفظ الملف", "Could not save the file") : tr("تعذّرت قراءة الملف", "Could not read the file");
                }
                final String fErr = err;
                final org.json.JSONObject b = read;
                h.post(new Runnable() {
                    public void run() {
                        if (isFinishing()) return;
                        if (fErr != null) status.setText(fErr);
                        else if (b == null) toast(tr("حُفظت النسخة ✓", "Backup saved ✓"));
                        else askRestore(b);
                    }
                });
            }
        }).start();
    }

    private void askRestore(final org.json.JSONObject b) {
        confirm(tr("تاريخ النسخة: ", "Backup from: ") + "\u200E" + b.optString("created", "?") + "\u200E\n"
                + tr("ستحل إعداداتها محل الإعدادات الحالية. متابعة؟", "Its settings replace the current ones. Continue?"), new Runnable() {
            public void run() {
                try {
                    String note = Backup.restore(LoginActivity.this, b);
                    toast((tr("تمت استعادة الإعدادات ✓", "Settings restored ✓") + " " + note).trim());
                    recreate();
                } catch (Backup.Bad e) {
                    status.setText(e.getMessage());
                }
            }
        });
    }

    // ------------------------------------------------------------------ look
    /** Colour of the cards: white on light themes, a little lighter than the background on the dark one. */
    private int CARD;

    private static int cardColor(int bg) {
        double lum = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255;
        if (lum > 0.5) return Color.WHITE;
        return Color.rgb(Math.min(255, Color.red(bg) + 22), Math.min(255, Color.green(bg) + 22), Math.min(255, Color.blue(bg) + 26));
    }

    private static int withAlpha(int c, int a) { return (c & 0x00FFFFFF) | (a << 24); }

    private static GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    /** Rounded buttons: filled for the main action, soft for the others. */
    private Button style(Button b, boolean primary) {
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? (cardColor(BG) == Color.WHITE ? Color.WHITE : BG) : TITLE);
        b.setBackground(round(primary ? TITLE : withAlpha(TITLE, 0x1F), dp(22)));
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setMinHeight(dp(46));
        b.setStateListAnimator(null);
        return b;
    }

    private Button newButton() { return style(new Button(this), false); }

    /** Unlocked with the password until this screen is closed (survives recreate()). */
    private static boolean sessionOpen;

    /** From the wizard's last page: the settings at the "Set up Home Assistant" card.
     *  @param unlocked the app password was chosen a moment ago in the same wizard, so it is not asked for again */
    static void openHaSetup(Activity from, boolean unlocked) {
        selSection = 0;
        if (unlocked) sessionOpen = true;
        from.startActivity(new Intent(from, LoginActivity.class).putExtra("settings", true).putExtra("ha", true));
    }
    /** When the screensaver preview was opened: coming back from it within 5 minutes needs no password. */
    private static long previewAt;

    /** The settings are behind the app password. */
    private void askPin(final View content) {
        final EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setHint(tr("كلمة سر التطبيق", "App password"));
        new Dlg()
                .setTitle(tr("إعدادات غرفة طفلي", "Baby's Room settings"))
                .setMessage(tr("نسيت كلمة السر؟ أطفئ switch.baby_room_kiosk_lock من Home Assistant، فتُفتح الإعدادات مرة واحدة بلا كلمة سر.",
                        "Forgot the password? Turn off switch.baby_room_kiosk_lock in Home Assistant; the settings then open once without it."))
                .setView(e)
                .setCancelable(false)
                .setPositiveButton(tr("فتح", "Open"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (Kiosk.checkPin(LoginActivity.this, e.getText().toString())) {
                            sessionOpen = true;
                            content.setVisibility(View.VISIBLE);
                        } else if (Prefs.loggedIn(LoginActivity.this)) {
                            toast(tr("كلمة السر غير صحيحة.", "Wrong password."));
                            finish();
                        } else {
                            askPin(content);
                        }
                    }
                })
                .setNegativeButton(tr("رجوع", "Back"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (Prefs.loggedIn(LoginActivity.this)) finish(); else askPin(content);
                    }
                })
                .show();
    }

    /** Kiosk (device owner) lock: the panel cannot be left. */
    private void kioskSettings(LinearLayout l) {
        TextView t = text(l, tr("وضع القفل (لا يمكن الخروج من التطبيق)", "Lock mode (the app cannot be left)"), 20);
        t.setTextColor(TITLE);
        t.setPadding(0, dp(18), 0, dp(4));
        if (!Kiosk.isOwner(this)) {
            text(l, tr("غير مفعّل. يُفعَّل مرة واحدة من الحاسوب: فعّل \"تصحيح USB\" في الهاتف، وصِله بالكابل، ثم نفّذ:", "Not on. Turn it on once from a computer: enable \"USB debugging\" on the phone, connect the cable, then run:"), 14)
                    .setTextColor(MUTED);
            TextView cmd = text(l, Kiosk.ADB_COMMAND, 13);
            cmd.setTextIsSelectable(true);
            if (Build.VERSION.SDK_INT >= 17) cmd.setTextDirection(View.TEXT_DIRECTION_LTR);
            cmd.setBackgroundColor(Color.WHITE); cmd.setTextColor(Color.rgb(0x33, 0x33, 0x33));
            cmd.setPadding(dp(8), dp(8), dp(8), dp(8));
            text(l, tr("إن رفض الأمر بسبب وجود حسابات: احذف حساب Google وحساب Samsung مؤقتاً من إعدادات الهاتف، ونفّذه مرة أخرى، ثم أعد الحسابات.", "If the command is refused because of accounts: remove the Google and Samsung accounts from the phone for a moment, run it again, then add the accounts back."), 13)
                    .setTextColor(MUTED);
            return;
        }
        final boolean hasPin = Prefs.pinHash(this).length() > 0;
        String state = Kiosk.active(this) ? tr("مفعّل ✓ — الهاتف مقفل على اللوحة", "On ✓ — the phone is locked to the panel")
                : !hasPin ? tr("اختر كلمة سر التطبيق (أعلى الصفحة) ليبدأ القفل", "Choose the app password (top of this page) to start the lock")
                : !Prefs.kiosk(this) ? tr("متوقف", "Off")
                : tr("خروج مؤقت حتى ", "Left for a while, until ") + new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date(Prefs.tempUnlockUntil(this)));
        text(l, tr("التطبيق \"مالك الجهاز\". الحالة: ", "The app is the \"device owner\". State: ") + state, 14).setTextColor(INK);
        check(l, tr("قفل الهاتف على اللوحة", "Lock the phone to the panel"), Prefs.kiosk(this), new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setKiosk(LoginActivity.this, on);
                if (on) Prefs.setTempUnlockUntil(LoginActivity.this, 0);
                kioskChanged();
            }
        });
        if (Kiosk.active(this)) {
            button(l, tr("خروج مؤقت إلى أندرويد (10 دقائق)", "Leave to Android for a while (10 minutes)"), new View.OnClickListener() {
                public void onClick(View v) {
                    Kiosk.startTempUnlock(LoginActivity.this);
                    Kiosk.apply(LoginActivity.this);
                    startActivity(new Intent(Settings.ACTION_SETTINGS));
                }
            });
        }
        button(l, tr("إلغاء وضع المالك نهائياً (يرجع الهاتف عادياً)", "Remove device owner for good (the phone becomes normal)"), new View.OnClickListener() {
            public void onClick(View v) {
                new Dlg()
                        .setMessage(tr("سيتوقف القفل، ويمكن حذف التطبيق. لإعادته يلزم أمر الحاسوب مرة أخرى. متابعة؟", "The lock stops and the app can be uninstalled. Turning it back on needs the computer command again. Continue?"))
                        .setPositiveButton(tr("نعم، ألغِه", "Yes, remove it"), new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                Kiosk.release(LoginActivity.this);
                                kioskChanged();
                            }
                        })
                        .setNegativeButton(tr("إلغاء", "Cancel"), null)
                        .show();
            }
        });
        text(l, tr("نسيت كلمة السر؟ أطفئ switch.baby_room_kiosk_lock من Home Assistant، فتُفتح الإعدادات مرة واحدة بلا كلمة سر.", "Forgot the password? Turn off switch.baby_room_kiosk_lock in Home Assistant; the settings then open once without it."), 13)
                .setTextColor(MUTED);
    }

    private void setPin() {
        final EditText a = new EditText(this), b = new EditText(this);
        for (EditText e : new EditText[]{a, b}) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        a.setHint(tr("كلمة السر الجديدة (" + Prefs.MIN_PASSWORD + " أحرف أو أرقام على الأقل)", "New password (at least " + Prefs.MIN_PASSWORD + " characters)"));
        b.setHint(tr("أعد كتابتها", "Type it again"));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        box.addView(a);
        box.addView(b);
        new Dlg()
                .setTitle(tr("كلمة سر التطبيق", "App password"))
                .setMessage(tr("تحمي إعدادات الهاتف، وتدخل بها إلى صفحة الإعدادات على الويب. اخترها بنفسك واحفظها.",
                        "It protects the phone's settings and signs you in to the web settings page. Choose it yourself and keep it."))
                .setView(box)
                .setPositiveButton(tr("حفظ", "Save"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String p = a.getText().toString();
                        if (p.length() < Prefs.MIN_PASSWORD) { toast(tr("كلمة السر " + Prefs.MIN_PASSWORD + " أحرف أو أرقام على الأقل", "The password needs at least " + Prefs.MIN_PASSWORD + " characters")); return; }
                        if (!p.equals(b.getText().toString())) { toast(tr("الكلمتان غير متطابقتين", "The two passwords differ")); return; }
                        Prefs.setPinHash(LoginActivity.this, Kiosk.hash(p));
                        Prefs.setPinBypass(LoginActivity.this, false);
                        RoomService rs = RoomService.instance;
                        if (rs != null) rs.startWeb();   // signs out the open web sessions
                        toast(tr("تم حفظ كلمة السر ✓", "Password saved ✓"));
                        kioskChanged();
                    }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    private void toast(String msg) { android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show(); }

    /** Web settings address (it can change: the phone's IP, or the next free port). */
    private String webAddress() {
        RoomService s = RoomService.instance;
        int port = s == null || s.webPort() == 0 ? Prefs.WEB_PORT : s.webPort();
        String ip = AppSettings.wifiIp(this);
        return "http://" + (ip.length() > 0 ? ip : "<IP>") + ":" + port;
    }

    /** First thing on the page: the app password, the web settings address, and how to come back here. */
    private void passwordAndWeb(LinearLayout l) {
        section(l, tr("🔑 كلمة سر التطبيق", "🔑 App password"));
        boolean has = Prefs.hasPassword(this);
        TextView st = text(l, has ? tr("محفوظة ✓ — تحمي هذه الإعدادات وصفحة الويب.", "Saved ✓ — it protects these settings and the web page.")
                : tr("لم تُختر بعد: أي شخص يستطيع فتح الإعدادات. اختر كلمة سر.", "Not chosen yet: anyone can open the settings. Choose a password."), 14);
        st.setTextColor(has ? INK : Color.rgb(0xC2, 0x18, 0x5B));
        button(l, has ? tr("تغيير كلمة السر", "Change the password") : tr("اختيار كلمة السر", "Choose a password"), new View.OnClickListener() {
            public void onClick(View v) { setPin(); }
        });
        if (Prefs.webEnabled(this)) {
            text(l, tr("💻 الإعدادات من المتصفح (على شبكة البيت):", "💻 Settings from a browser (on the home network):"), 14);
            TextView u = text(l, webAddress(), 18);
            u.setTextIsSelectable(true);
            u.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            u.setTextColor(TITLE);
            if (Build.VERSION.SDK_INT >= 17) u.setTextDirection(View.TEXT_DIRECTION_LTR);
        }
        text(l, tr("للعودة إلى هذه الإعدادات من اللوحة: اضغط مطوّلاً (ثانية) على الزاوية العليا اليسرى، أو اضغط على الساعة 5 مرات.",
                "To come back to these settings from the panel: long-press (1 s) the top-left corner, or tap the clock 5 times."), 13).setTextColor(MUTED);
    }

    private void kioskChanged() {
        Kiosk.apply(this);
        RoomService s = RoomService.instance;
        if (s != null) s.publishLayout();
        recreate();
    }

    /** Colours of the chosen theme (set in onCreate). */
    private int BG, INK, TITLE, MUTED;

    /** Entities shown on the panel, chosen from a list fetched from Home Assistant. */
    private void entitySettings(LinearLayout l) {
        TextView t = text(l, tr("كيانات اللوحة", "Panel entities"), 20);
        t.setTextColor(TITLE);
        t.setPadding(0, dp(18), 0, dp(4));
        if (!Prefs.loggedIn(this)) {
            text(l, tr("سجّل الدخول أولاً، ثم افتح الإعدادات لاختيار الكيانات من قائمة Home Assistant.", "Sign in first, then open the settings to pick the entities from Home Assistant."), 13).setTextColor(MUTED);
        } else {
            text(l, tr("اضغط على أي زر لاختيار الكيان من قائمة Home Assistant. التغيير يظهر على اللوحة فوراً.", "Tap a button to pick the entity from Home Assistant. The panel changes at once."), 13).setTextColor(MUTED);
            for (final String[] role : Prefs.ROLES) {
                final TextView[] b = new TextView[1];
                b[0] = valueRow(l, roleLabel(role), new View.OnClickListener() {
                    public void onClick(View v) { pickEntity(role, b[0]); }
                });
                b[0].setSingleLine(true);
                b[0].setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                b[0].setMaxWidth(dp(300));
                if (Build.VERSION.SDK_INT >= 17) b[0].setTextDirection(View.TEXT_DIRECTION_LTR);
                showEntity(b[0], role[0]);
            }
        }
        babyName = field(l, tr("اسم الطفل (يظهر في البطاقة)", "Baby's name (shown on the card)"), Prefs.babyName(this), InputType.TYPE_TEXT_VARIATION_NORMAL);
        birth = field(l, tr("تاريخ الميلاد (سنة-شهر-يوم، مثل 2025-01-31)", "Birth date (year-month-day, e.g. 2025-01-31)"), Prefs.birth(this), InputType.TYPE_TEXT_VARIATION_NORMAL);
        text(l, tr("الاسم والتاريخ يُحفظان بزر «حفظ وفتح اللوحة» في الأسفل.", "The name and date are saved with the \u201cSave and open the panel\u201d button below."), 13).setTextColor(MUTED);
    }

    // ------------------------------------------------------------------ extra entities
    /** Entities added by hand; shown in the panel's "More devices" card. */
    private void extrasSettings(LinearLayout l) {
        section(l, tr("كيانات إضافية للوحة", "Extra panel entities"));
        text(l, tr("أضف أي كيان من Home Assistant (مفتاح، ضوء، مروحة، حساس، باب، سكربت…) فيظهر في بطاقة \"أجهزة أخرى\". "
                + "الضغط عليه في اللوحة يشغّله أو يطفئه. الأقفال تُعرض فقط. الحد الأقصى " + Prefs.MAX_EXTRAS + ".",
                "Add any Home Assistant entity (switch, light, fan, sensor, door, script…); it shows in the \"More devices\" card. "
                + "Tapping it on the panel turns it on or off. Locks are shown only. At most " + Prefs.MAX_EXTRAS + "."), 13).setTextColor(MUTED);
        final JSONArray ex = Prefs.extras(this);
        for (int i = 0; i < ex.length(); i++) {
            final int idx = i;
            JSONObject e = ex.optJSONObject(i);
            String name = e.optString("name", "");
            Button b = newButton();
            b.setAllCaps(false);
            b.setText((name.length() > 0 ? name + "\n" : "") + e.optString("id"));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { editExtra(ex, idx); }
            });
            l.addView(b, new LinearLayout.LayoutParams(-1, -2));
        }
        if (ex.length() == 0) text(l, tr("لا توجد كيانات إضافية بعد.", "No extra entities yet."), 14);
        if (!Prefs.loggedIn(this)) return;
        if (ex.length() < Prefs.MAX_EXTRAS) {
            button(l, tr("➕ إضافة كيان", "➕ Add an entity"), new View.OnClickListener() {
                public void onClick(final View v) {
                    v.setEnabled(false);
                    status.setText(tr("جارٍ جلب القائمة من Home Assistant…", "Getting the list from Home Assistant…"));
                    new Thread(new Runnable() {
                        public void run() {
                            List<JSONObject> items = null;
                            String err = null;
                            try { items = EntityList.any(LoginActivity.this); }
                            catch (HaAuth.AuthException e) { err = e.getMessage(); }
                            catch (Exception e) { err = netError(e); }
                            final List<JSONObject> fItems = items;
                            final String fErr = err;
                            h.post(new Runnable() {
                                public void run() {
                                    v.setEnabled(true);
                                    status.setText(fErr == null ? "" : fErr);
                                    if (fErr == null) pickExtra(ex, fItems);
                                }
                            });
                        }
                    }).start();
                }
            });
        }
    }

    /** Searchable list of every entity, plus "type the id". */
    private void pickExtra(final JSONArray ex, final List<JSONObject> items) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(12), 0);
        final EditText search = new EditText(this);
        search.setHint(tr("بحث (الاسم أو المعرّف)", "Search (name or id)"));
        search.setSingleLine(true);
        box.addView(search);
        final List<String> labels = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        final android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);
        final Runnable refill = new Runnable() {
            public void run() {
                String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                labels.clear(); ids.clear();
                labels.add(tr("✎ كتابة المعرّف يدوياً", "✎ Type the entity id")); ids.add("");
                for (JSONObject it : items) {
                    String id = it.optString("id"), name = it.optString("name");
                    if (q.length() > 0 && !(id + " " + name).toLowerCase(Locale.ROOT).contains(q)) continue;
                    if (labels.size() > 300) break;
                    labels.add(name + "   (" + it.optString("state") + ")\n" + id);
                    ids.add(id);
                }
                ad.notifyDataSetChanged();
            }
        };
        refill.run();
        android.widget.ListView lv = new android.widget.ListView(this);
        lv.setAdapter(ad);
        box.addView(lv, new LinearLayout.LayoutParams(-1, dp(300)));
        final AlertDialog dlg = new Dlg()
                .setTitle(tr("إضافة كيان للوحة", "Add an entity to the panel"))
                .setView(box)
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .create();
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(android.text.Editable e) { refill.run(); }
        });
        lv.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            public void onItemClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                dlg.dismiss();
                if (pos == 0) askExtraId(ex);
                else askExtraName(ex, -1, ids.get(pos), "");
            }
        });
        dlg.show();
    }

    private void askExtraId(final JSONArray ex) {
        final EditText in = new EditText(this);
        in.setHint("switch.fan");
        in.setSingleLine(true);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new Dlg()
                .setTitle(tr("معرّف الكيان", "Entity id"))
                .setView(in)
                .setPositiveButton(tr("التالي", "Next"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String id = in.getText().toString().trim().toLowerCase(Locale.ROOT);
                        if (!id.matches(Prefs.ENTITY_ID_RE)) {
                            status.setText(tr("معرّف غير صحيح: ", "Not a valid entity id: ") + id);
                            return;
                        }
                        askExtraName(ex, -1, id, "");
                    }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    /** Asks for an optional display name, then saves (idx -1 = add). */
    private void askExtraName(final JSONArray ex, final int idx, final String id, String current) {
        final EditText in = new EditText(this);
        in.setText(current);
        in.setHint(tr("اتركه فارغاً لاستعمال اسم Home Assistant", "Leave empty to use the Home Assistant name"));
        in.setSingleLine(true);
        new Dlg()
                .setTitle(tr("الاسم على اللوحة (اختياري)", "Name on the panel (optional)"))
                .setMessage(id)
                .setView(in)
                .setPositiveButton(tr("حفظ", "Save"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try {
                            JSONObject e = new JSONObject().put("id", id).put("name", in.getText().toString().trim());
                            if (idx < 0) ex.put(e); else ex.put(idx, e);
                            saveExtras(ex);
                        } catch (Exception ignored) {}
                    }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    private void editExtra(final JSONArray ex, final int idx) {
        final JSONObject e = ex.optJSONObject(idx);
        String[] opts = idx > 0
                ? new String[]{tr("تغيير الاسم", "Rename"), tr("حذف من اللوحة", "Remove from the panel"), tr("نقل إلى الأعلى", "Move up")}
                : new String[]{tr("تغيير الاسم", "Rename"), tr("حذف من اللوحة", "Remove from the panel")};
        new Dlg()
                .setTitle(e.optString("id"))
                .setItems(opts, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        try {
                            if (which == 0) { askExtraName(ex, idx, e.optString("id"), e.optString("name")); return; }
                            JSONArray out = new JSONArray();
                            for (int i = 0; i < ex.length(); i++) {
                                if (which == 1 && i == idx) continue;
                                if (which == 2 && i == idx - 1) { out.put(ex.get(idx)); out.put(ex.get(i)); i++; continue; }
                                out.put(ex.get(i));
                            }
                            saveExtras(out);
                        } catch (Exception ignored) {}
                    }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    private void saveExtras(JSONArray ex) {
        String err = Prefs.setExtras(this, ex);
        if (err != null) { status.setText(err); return; }
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.reloadPage();
        RoomService s = RoomService.instance;
        if (s != null) s.publishLayout();
        recreate();
    }

    private void showEntity(TextView b, String role) {
        String id = Prefs.entity(this, role);
        b.setText(id.length() == 0 ? tr("— لم يُختر بعد —", "— not chosen yet —")
                : Prefs.NONE.equals(id) ? tr("بدون", "None") : id);
    }

    private void pickEntity(final String[] role, final TextView b) {
        b.setEnabled(false);
        b.setText(tr("جارٍ جلب القائمة من Home Assistant…", "Getting the list from Home Assistant…"));
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                final List<String[]> items = new ArrayList<>();   // {id, label}
                try {
                    JSONArray all = HaAuth.states(LoginActivity.this);
                    List<String[]> loose = new ArrayList<>();
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject e = all.getJSONObject(i);
                        String id = e.getString("entity_id");
                        if (!id.startsWith(role[2] + ".")) continue;
                        JSONObject a = e.optJSONObject("attributes");
                        String fn = a == null ? "" : a.optString("friendly_name", "");
                        String dc = a == null ? "" : a.optString("device_class", "");
                        String unit = a == null ? "" : a.optString("unit_of_measurement", "");
                        String label = (fn.length() > 0 ? fn : id) + "   (" + e.optString("state") + (unit.length() > 0 ? " " + unit : "") + ")\n" + id;
                        if (role[3].length() == 0 || role[3].equals(dc)) items.add(new String[]{id, label});
                        else loose.add(new String[]{id, label});
                    }
                    if (items.isEmpty()) items.addAll(loose);
                    Collections.sort(items, new Comparator<String[]>() {
                        int rank(String id) {
                            String x = id.toLowerCase(Locale.ROOT);
                            return x.contains("nursery") || x.contains("baby") || x.contains("bedroom") ? 0 : 1;
                        }
                        public int compare(String[] p, String[] q) {
                            int r = rank(p[0]) - rank(q[0]);
                            return r != 0 ? r : p[0].compareTo(q[0]);
                        }
                    });
                } catch (HaAuth.AuthException e) {
                    err = e.getMessage();
                } catch (Exception e) {
                    err = netError(e);
                }
                final String fErr = err;
                h.post(new Runnable() {
                    public void run() {
                        b.setEnabled(true);
                        showEntity(b, role[0]);
                        status.setText(fErr == null ? "" : fErr);
                        showPicker(role, b, items);   /* without the list it still offers typing the id, or None */
                    }
                });
            }
        }).start();
    }

    private void showPicker(final String[] role, final TextView b, final List<String[]> items) {
        final boolean optional = Prefs.optionalRole(role[0]);
        final List<String> labels = new ArrayList<>();
        labels.add(tr("✎ كتابة المعرّف يدوياً", "✎ Type the entity id"));
        if (optional) labels.add("light".equals(role[0]) ? tr("— بدون (إخفاء أزرار الضوء) —", "— None (hide the light buttons) —")
                : tr("— بدون (إخفاء البطاقة) —", "— None (hide the card) —"));
        for (String[] it : items) labels.add(it[1]);
        final int skip = optional ? 2 : 1;
        new Dlg()
                .setTitle(roleLabel(role))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) { typeEntity(role, b); return; }
                        if (optional && which == 1) { chooseEntity(role[0], "light".equals(role[0]) ? "" : Prefs.NONE, b); return; }
                        chooseEntity(role[0], items.get(which - skip)[0], b);
                    }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    private void typeEntity(final String[] role, final TextView b) {
        final EditText e = new EditText(this);
        e.setText(Prefs.entity(this, role[0]));
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new Dlg()
                .setTitle(roleLabel(role))
                .setView(e)
                .setPositiveButton(tr("حفظ", "Save"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { chooseEntity(role[0], e.getText().toString().trim(), b); }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    private void chooseEntity(String role, String id, TextView b) {
        Prefs.setEntity(this, role, id);
        showEntity(b, role);
        status.setText(tr("تم الحفظ ✓", "Saved ✓"));
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.reloadPage();
    }

    /** What the panel shows, screensaver and pick-up — applied at once and reported to Home Assistant. */
    private void displaySettings(LinearLayout l) {
        TextView t = text(l, tr("ما يظهر على الشاشة", "What the screen shows"), 20);
        t.setTextColor(TITLE);
        t.setPadding(0, dp(18), 0, dp(4));
        text(l, tr("يمكن التحكم بها أيضاً من Home Assistant (مفاتيح Show … في جهاز ESPHome).", "Also controllable from Home Assistant (the Show … switches of the ESPHome device)."), 13).setTextColor(MUTED);
        for (int i = 0; i < Prefs.ELEMENTS.length; i++) {
            final String key = Prefs.ELEMENTS[i];
            check(l, Prefs.elementName(this, i), Prefs.shown(this, key), new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean on) { Prefs.setShown(LoginActivity.this, key, on); layoutChanged(); }
            });
        }
        t = text(l, tr("شاشة التوقف", "Screensaver"), 20);
        t.setTextColor(TITLE);
        t.setPadding(0, dp(18), 0, dp(4));
        check(l, tr("تشغيل شاشة التوقف (وجه طفل متحرك مع الساعة والحرارة، وإضاءة أخفض)", "Use the screensaver (clock and temperature, with a dimmer screen)"), Prefs.saver(this),
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) { Prefs.setSaver(LoginActivity.this, on); layoutChanged(); }
                });
        saverStyleSettings(l);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView mins = new TextView(this);
        mins.setTextColor(INK);
        mins.setTextSize(16);
        mins.setPadding(dp(12), 0, dp(12), 0);
        final Runnable showMins = new Runnable() {
            public void run() { mins.setText(tr("تظهر بعد ", "Shows after ") + Math.round(Prefs.saverMinutes(LoginActivity.this)) + tr(" دقيقة بلا لمس", " min without touch")); }
        };
        showMins.run();
        Button minus = newButton(), plus = newButton();
        minus.setText("−");
        plus.setText("+");
        View.OnClickListener step = new View.OnClickListener() {
            public void onClick(View v) {
                float m = Prefs.saverMinutes(LoginActivity.this) + (v.getTag() == null ? -1 : 1);
                Prefs.setSaverMinutes(LoginActivity.this, Math.max(1, Math.min(30, m)));
                showMins.run();
                layoutChanged();
            }
        };
        plus.setTag("+");
        minus.setOnClickListener(step);
        plus.setOnClickListener(step);
        stepRow(l, row, mins, minus, plus);
        check(l, tr("إظهار اللوحة عند حمل الهاتف أو تحريكه (حتى في وضع الليل)", "Show the panel when the phone is picked up or moved (also at night)"), Prefs.wakeOnPickup(this),
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) { Prefs.setWakeOnPickup(LoginActivity.this, on); layoutChanged(); }
                });
    }

    /** Cry detector: on/off, sensitivity, auto-soothe. */
    private void crySettings(LinearLayout l) {
        TextView t = text(l, tr("👂 كاشف البكاء", "👂 Cry detector"), 20);
        t.setTextColor(TITLE);
        t.setPadding(0, dp(18), 0, dp(4));
        text(l, tr("يستمع الهاتف إلى الغرفة ويخبر Home Assistant عندما يبكي الطفل. الصوت يُحلَّل داخل الهاتف فقط، ولا يُسجَّل ولا يُرسل.",
                "The phone listens to the room and tells Home Assistant when the baby cries. The sound is analysed on the phone only; it is never recorded or sent."), 13).setTextColor(MUTED);
        check(l, tr("تشغيل كاشف البكاء (يحتاج إذن الميكروفون)", "Turn on the cry detector (needs the microphone permission)"), Prefs.cryOn(this),
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        Prefs.setCryOn(LoginActivity.this, on);
                        if (on && !CryDetector.permitted(LoginActivity.this) && Build.VERSION.SDK_INT >= 23) {
                            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 7);
                        }
                        cryChanged();
                    }
                });
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView val = new TextView(this);
        val.setTextSize(16);
        val.setTextColor(INK);
        val.setPadding(dp(12), 0, dp(12), 0);
        final Runnable show = new Runnable() {
            public void run() {
                val.setText(tr("الحساسية: ", "Sensitivity: ") + Prefs.crySensitivity(LoginActivity.this)
                        + tr(" من 10 (أعلى = يلتقط البكاء الخفيف)", " of 10 (higher = also soft crying)"));
            }
        };
        show.run();
        Button minus = newButton(), plus = newButton();
        minus.setText("−");
        plus.setText("+");
        View.OnClickListener step = new View.OnClickListener() {
            public void onClick(View v) {
                Prefs.setCrySensitivity(LoginActivity.this, Prefs.crySensitivity(LoginActivity.this) + (v.getTag() == null ? -1 : 1));
                show.run();
                cryChanged();
            }
        };
        plus.setTag("+");
        minus.setOnClickListener(step);
        plus.setOnClickListener(step);
        stepRow(l, row, val, minus, plus);
        check(l, tr("تهدئة تلقائية: عند البكاء يعمل آخر صوت نوم لمدة 30 دقيقة (إن لم يكن صوت يعمل)",
                "Auto soothe: when crying starts, play the last sleep sound for 30 minutes (if nothing is playing)"), Prefs.autoSoothe(this),
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) { Prefs.setAutoSoothe(LoginActivity.this, on); cryChanged(); }
                });
        text(l, tr("يتوقف الكاشف مؤقتاً أثناء تشغيل الموسيقى أو نبض القلب أو الكلام من الهاتف، لأنها تشبه البكاء. أصوات الضجيج والمطر والأمواج لا تؤثر عليه.",
                "The detector pauses while the phone plays music, the heartbeat or speech, because they sound like crying. Noise, rain and wave sounds do not affect it."), 12).setTextColor(MUTED);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        cryChanged();
        if (!CryDetector.permitted(this)) {
            status.setText(tr("بدون إذن الميكروفون لا يعمل كاشف البكاء. اسمح به من إعدادات أندرويد > التطبيقات > غرفة طفلي > الأذونات.",
                    "Without the microphone permission the cry detector cannot work. Allow it in Android settings > Apps > Baby's Room > Permissions."));
        }
    }

    private void cryChanged() {
        RoomService s = RoomService.instance;
        if (s != null) s.cryConfigChanged();
    }

    /** Language of the app, the panel and the setup wizard. */
    private void languageSettings(LinearLayout l) {
        TextView t = text(l, "اللغة · Language", 20);
        t.setTextColor(TITLE);
        t.setPadding(0, dp(12), 0, dp(4));
        LinearLayout row = null;
        for (int i = 0; i < Lang.CODES.length; i++) {
            if (i % 3 == 0) { row = new LinearLayout(this); l.addView(row); }
            final String code = Lang.CODES[i];
            Button b = newButton();
            b.setAllCaps(false);
            boolean cur = code.equals(Prefs.lang(this));
            b.setText((cur ? "✓ " : "") + Lang.NAMES[i]);
            if (cur) style(b, true);
            b.setEnabled(!cur);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { setLanguage(code); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            row.addView(b, lp);
        }
    }

    private void setLanguage(String code) {
        Prefs.setLang(this, code);
        RoomService s = RoomService.instance;
        if (s != null) { s.publishLayout(); s.updateNotification(); }
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.applyLanguage();
        recreate();
    }

    /** Colour theme of the panel, screensavers, web page and this screen. */
    private void themeSettings(LinearLayout l) {
        section(l, tr("الثيم", "Theme"));
        TextView b = valueRow(l, tr("ألوان التطبيق", "App colours"), new View.OnClickListener() {
            public void onClick(View v) {
                String[] names = new String[Prefs.THEMES.length];
                for (int i = 0; i < names.length; i++) names[i] = Prefs.themeName(LoginActivity.this, i);
                new Dlg()
                        .setTitle(tr("ثيم التطبيق", "App theme"))
                        .setSingleChoiceItems(names, Prefs.themeIndex(LoginActivity.this), new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                d.dismiss();
                                RoomService s = RoomService.instance;
                                if (s != null) s.onSelectCommand(s.themeSel, Prefs.THEME_NAMES_EN[which]);
                                else Prefs.setTheme(LoginActivity.this, Prefs.THEMES[which]);
                                h.postDelayed(new Runnable() { public void run() { recreate(); } }, 200);
                            }
                        })
                        .setNegativeButton(tr("إلغاء", "Cancel"), null)
                        .show();
            }
        });
        b.setText("🎨 " + Prefs.themeName(this, Prefs.themeIndex(this)) + "  ▾");
    }

    /** ESPHome encryption key: shown here to paste in Home Assistant. */
    private void encryptionSettings(LinearLayout l) {
        section(l, tr("تشفير ESPHome", "ESPHome encryption"));
        final boolean on = Prefs.encryption(this);
        if (on) {
            text(l, tr("مفعّل 🔒. عند إضافة الجهاز في Home Assistant (أو عندما يطلب المفتاح) الصق هذا المفتاح:",
                    "On 🔒. When adding the device in Home Assistant (or when it asks for the key), paste this key:"), 14);
            TextView k = text(l, Prefs.apiKey(this), 15);
            k.setTextIsSelectable(true);
            k.setTypeface(android.graphics.Typeface.MONOSPACE);
            if (Build.VERSION.SDK_INT >= 17) k.setTextDirection(View.TEXT_DIRECTION_LTR);
            k.setBackgroundColor(Color.WHITE);
            k.setTextColor(Color.rgb(0x33, 0x33, 0x33));
            k.setPadding(dp(8), dp(8), dp(8), dp(8));
            button(l, tr("نسخ المفتاح", "Copy the key"), new View.OnClickListener() {
                public void onClick(View v) {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("ESPHome key", Prefs.apiKey(LoginActivity.this)));
                    status.setText(tr("تم نسخ المفتاح ✓", "Key copied ✓"));
                }
            });
            button(l, tr("إنشاء مفتاح جديد", "Make a new key"), new View.OnClickListener() {
                public void onClick(View v) {
                    confirm(tr("سيتوقف اتصال Home Assistant حتى تلصق المفتاح الجديد فيه. متابعة؟",
                            "Home Assistant disconnects until you paste the new key in it. Continue?"), new Runnable() {
                        public void run() {
                            Prefs.setApiKey(LoginActivity.this, com.babyroom.panel.esphome.Noise.newKeyBase64());
                            encryptionChanged();
                        }
                    });
                }
            });
        } else {
            text(l, tr("متوقف: الاتصال مع Home Assistant غير مشفّر (اترك حقل المفتاح فارغاً فيه).",
                    "Off: the connection to Home Assistant is not encrypted (leave the key empty there)."), 14);
        }
        check(l, tr("تشفير الاتصال مع Home Assistant (موصى به)", "Encrypt the connection to Home Assistant (recommended)"), on,
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Prefs.setEncryption(LoginActivity.this, v);
                        encryptionChanged();
                    }
                });
    }

    private void encryptionChanged() {
        RoomService s = RoomService.instance;
        if (s != null) s.applyEncryption();
        recreate();
    }

    /** Web settings page: address and access code. */
    private void webSettings(LinearLayout l) {
        section(l, tr("صفحة الإعدادات على الويب", "Web settings page"));
        final RoomService s = RoomService.instance;
        boolean on = Prefs.webEnabled(this);
        if (on) {
            int port = s == null || s.webPort() == 0 ? Prefs.WEB_PORT : s.webPort();
            String ip = AppSettings.wifiIp(this);
            text(l, tr("افتح من أي جهاز على شبكة البيت:", "Open from any device on the home network:"), 14);
            TextView u = text(l, "http://" + (ip.length() > 0 ? ip : "<IP>") + ":" + port, 17);
            u.setTextIsSelectable(true);
            u.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            if (Build.VERSION.SDK_INT >= 17) u.setTextDirection(View.TEXT_DIRECTION_LTR);
            text(l, tr("الدخول بكلمة سر التطبيق.", "Sign in with the app password."), 14).setTextColor(MUTED);
        }
        check(l, tr("تشغيل صفحة الإعدادات على الويب", "Turn on the web settings page"), on, new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean v) {
                Prefs.setWebEnabled(LoginActivity.this, v);
                if (s != null) s.startWeb();
                recreate();
            }
        });
    }

    private void section(LinearLayout l, String title) {
        TextView t = text(l, title, 17);
        t.setTextColor(TITLE);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(8), 0, dp(4));
    }

    private void confirm(String msg, final Runnable yes) {
        new Dlg().setMessage(msg)
                .setPositiveButton(tr("متابعة", "Continue"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { yes.run(); }
                })
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .show();
    }

    /** How the date is written on the panel and the screensaver, and the Hijri date on or off. */
    private void dateSettings(LinearLayout l) {
        section(l, tr("📅 التاريخ", "📅 Date"));
        choice(l, tr("الشكل: ", "Format: "), tr("شكل التاريخ", "Date format"), Prefs.DATE_FMTS,
                Prefs.tr(this, Prefs.DATE_NAMES_AR, Prefs.DATE_NAMES_EN), new Prefs.Getter() {
                    public String get() { return Prefs.dateFmt(LoginActivity.this); }
                    public void set(String v) { Prefs.setDateFmt(LoginActivity.this, v); }
                });
        choice(l, tr("أسماء الأشهر: ", "Arabic months: "), tr("أسماء الأشهر بالعربية", "Arabic month names"), Prefs.MONTH_SETS,
                Prefs.tr(this, Prefs.MONTH_NAMES_AR, Prefs.MONTH_NAMES_EN), new Prefs.Getter() {
                    public String get() { return Prefs.monthSet(LoginActivity.this); }
                    public void set(String v) { Prefs.setMonthSet(LoginActivity.this, v); }
                });
        check(l, tr("إظهار التاريخ الهجري", "Show the Hijri date"), Prefs.hijri(this), new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) { Prefs.setHijri(LoginActivity.this, on); layoutChanged(); }
        });
    }

    /** Units for the baby's weight and height, and for the temperatures. */
    private void unitSettings(LinearLayout l) {
        section(l, tr("⚖️ وحدات القياس", "⚖️ Units"));
        choice(l, tr("الوزن والطول: ", "Weight and height: "), tr("وحدات الوزن والطول", "Weight and height units"), Prefs.SIZE_UNITS,
                Prefs.tr(this, Prefs.SIZE_NAMES_AR, Prefs.SIZE_NAMES_EN), new Prefs.Getter() {
                    public String get() { return Prefs.sizeUnit(LoginActivity.this); }
                    public void set(String v) { Prefs.setSizeUnit(LoginActivity.this, v); }
                });
        choice(l, tr("الحرارة: ", "Temperature: "), tr("وحدة الحرارة", "Temperature unit"), Prefs.TEMP_UNITS,
                Prefs.tr(this, Prefs.TEMP_NAMES_AR, Prefs.TEMP_NAMES_EN), new Prefs.Getter() {
                    public String get() { return Prefs.tempUnit(LoginActivity.this); }
                    public void set(String v) { Prefs.setTempUnit(LoginActivity.this, v); }
                });
    }

    /** A button that shows the current value and opens a list to pick another. */
    private void choice(LinearLayout l, final String prefix, final String title, final String[] keys, final String[] names, final Prefs.Getter g) {
        final TextView[] b = new TextView[1];
        final Runnable show = new Runnable() {
            public void run() { b[0].setText(names[Math.max(0, Prefs.index(keys, g.get()))] + "  ▾"); }
        };
        b[0] = valueRow(l, prefix.replaceAll("[:\\s]+$", ""), new View.OnClickListener() {
            public void onClick(View v) {
                new Dlg()
                        .setTitle(title)
                        .setSingleChoiceItems(names, Math.max(0, Prefs.index(keys, g.get())), new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                g.set(keys[which]);
                                show.run();
                                layoutChanged();
                                d.dismiss();
                            }
                        })
                        .setNegativeButton(tr("إلغاء", "Cancel"), null)
                        .show();
            }
        });
        show.run();
    }

    /** Which screensaver design is shown (also a select in Home Assistant). */
    private void saverStyleSettings(LinearLayout l) {
        final TextView[] b = new TextView[1];
        final Runnable show = new Runnable() {
            public void run() {
                b[0].setText(Prefs.saverName(LoginActivity.this, Prefs.saverIndex(Prefs.saverStyle(LoginActivity.this))) + "  ▾");
            }
        };
        b[0] = valueRow(l, tr("التصميم", "Design"), new View.OnClickListener() {
            public void onClick(View v) {
                String[] names = new String[Prefs.SAVER_STYLES.length];
                for (int i = 0; i < names.length; i++) names[i] = Prefs.saverName(LoginActivity.this, i);
                new Dlg()
                        .setTitle(tr("تصميم شاشة التوقف", "Screensaver design"))
                        .setSingleChoiceItems(names, Prefs.saverIndex(Prefs.saverStyle(LoginActivity.this)), new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                Prefs.setSaverStyle(LoginActivity.this, Prefs.SAVER_STYLES[which]);
                                show.run();
                                layoutChanged();
                                d.dismiss();
                            }
                        })
                        .setNegativeButton(tr("إلغاء", "Cancel"), null)
                        .show();
            }
        });
        show.run();
        button(l, tr("معاينة شاشة التوقف الآن", "Preview the screensaver now"), new View.OnClickListener() {
            public void onClick(View v) {
                previewAt = System.currentTimeMillis();   /* a tap on the preview brings the settings back */
                startActivity(new Intent(LoginActivity.this, MainActivity.class).putExtra("saver", true).putExtra("preview", true)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK));
                finish();
            }
        });
        text(l, tr("صورة الطفل تختارها من قسم الطفل والكيانات. بدونها يظهر وجه الطفل.",
                "Choose the baby photo in the Baby & entities section. Without it the baby face is shown."), 13)
                .setTextColor(MUTED);
    }

    private String roleLabel(String[] role) {
        for (int i = 0; i < Prefs.ROLES.length; i++) if (Prefs.ROLES[i] == role) return Prefs.roleName(this, i);
        return role[1];
    }

    private String tr(String ar, String en) { return Prefs.tr(this, ar, en); }

    /** Every dialog of the settings: the app's colours, and right to left in Arabic. */
    private class Dlg extends AlertDialog.Builder {
        Dlg() { super(LoginActivity.this, R.style.BabyDialog); }
        @Override public AlertDialog create() {
            AlertDialog d = super.create();
            if (Build.VERSION.SDK_INT >= 17 && d.getWindow() != null)
                d.getWindow().getDecorView().setLayoutDirection(Prefs.rtl(LoginActivity.this)
                        ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            return d;
        }
    }

    /** Home Assistant could not be reached: say it plainly (the details go to the log). */
    private String netError(Exception e) {
        android.util.Log.w("BabyRoom", "Home Assistant not reached", e);
        return tr("تعذّر الوصول إلى Home Assistant. تأكد أن الجهاز على شبكة البيت وأن العنوان صحيح.",
                "Home Assistant cannot be reached. Check that this device is on the home Wi-Fi and the address is right.");
    }

    private void layoutChanged() {
        RoomService s = RoomService.instance;
        if (s != null) s.publishLayout();
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.applyLayout();
    }

    /** A setting with a switch at the end of the row; the whole row toggles it. */
    private CompoundButton check(LinearLayout l, String label, boolean on, CompoundButton.OnCheckedChangeListener cl) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(54));
        row.setPadding(0, dp(6), 0, dp(6));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(INK);
        t.setTextSize(16);
        t.setPadding(0, 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        final Switch c = new Switch(this);
        c.setChecked(on);
        styleSwitch(c);
        c.setOnCheckedChangeListener(cl);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.setMarginStart(dp(16));
        row.addView(c, sl);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { c.toggle(); }
        });
        divider(l);
        row.setTag("row");
        l.addView(row);
        return c;
    }

    /** A setting row: its name on one side, the current value (tap to change) on the other. @return the value text. */
    private TextView valueRow(LinearLayout l, String label, View.OnClickListener cl) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(54));
        row.setPadding(0, dp(6), 0, dp(6));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(INK);
        t.setTextSize(16);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView v = new TextView(this);
        v.setTextColor(TITLE);
        v.setTextSize(15);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v.setPadding(dp(14), dp(8), dp(14), dp(8));
        v.setBackground(round(withAlpha(TITLE, 0x18), dp(12)));
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-2, -2);
        vl.setMarginStart(dp(16));
        row.addView(v, vl);
        row.setOnClickListener(cl);
        divider(l);
        row.setTag("row");
        l.addView(row);
        return v;
    }

    /** A row with a label (that shows the value) and − / + buttons at its end. */
    private void stepRow(LinearLayout l, LinearLayout row, TextView label, Button minus, Button plus) {
        row.removeAllViews();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(54));
        row.setPadding(0, dp(6), 0, dp(6));
        label.setPadding(0, 0, 0, 0);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        for (Button b : new Button[]{minus, plus}) {
            b.setTextSize(20);
            b.setPadding(0, 0, 0, 0);
            b.setBackground(round(withAlpha(TITLE, 0x18), dp(22)));
            b.setTextColor(TITLE);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(44), dp(44));
            bl.setMarginStart(dp(10));
            row.addView(b, bl);
        }
        divider(l);
        row.setTag("row");
        l.addView(row);
    }

    /** A thin line between two setting rows (none above the first row after a heading). */
    private void divider(LinearLayout l) {
        if (l.getChildCount() == 0) return;
        if (!"row".equals(l.getChildAt(l.getChildCount() - 1).getTag())) return;
        View d = new View(this);
        d.setBackgroundColor(withAlpha(MUTED, 0x2A));
        l.addView(d, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2)));
    }

    /** The same rounded switch on every Android version (the old theme drew only the word ON / OFF). */
    private void styleSwitch(Switch c) {
        c.setShowText(false);
        c.setTextOn("");
        c.setTextOff("");
        int off = Color.rgb(0xCF, 0xC6, 0xCC);
        int[][] st = {{android.R.attr.state_checked}, {}};
        android.graphics.drawable.StateListDrawable track = new android.graphics.drawable.StateListDrawable();
        track.addState(st[0], pill(TITLE, 0, 0));
        track.addState(st[1], pill(off, 0, 0));
        android.graphics.drawable.StateListDrawable thumb = new android.graphics.drawable.StateListDrawable();
        thumb.addState(st[0], knob(TITLE));
        thumb.addState(st[1], knob(off));
        c.setTrackDrawable(track);
        c.setThumbDrawable(thumb);
        c.setSwitchMinWidth(dp(54));
        c.setThumbTextPadding(0);
    }
    private GradientDrawable pill(int color, int w, int h) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(15));
        g.setSize(dp(54), dp(30));
        return g;
    }
    private GradientDrawable knob(int ring) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Color.WHITE);
        g.setStroke(dp(3), ring);
        g.setSize(dp(30), dp(30));
        return g;
    }

    private final Runnable refreshInfo = new Runnable() {
        public void run() {
            RoomService s = RoomService.instance;
            String ip = wifiIp();
            boolean exempt = true;
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                exempt = pm.isIgnoringBatteryOptimizations(getPackageName());
            }
            info.setText(tr("عنوان الهاتف: ", "Phone address: ") + ip + tr("   منفذ ESPHome: ", "   ESPHome port: ") + (s == null || s.port == 0 ? Prefs.API_PORT : s.port)
                    + tr("\nاسم الجهاز (ESPHome): ", "\nDevice name (ESPHome): ") + Prefs.slug(Prefs.deviceName(LoginActivity.this))
                    + tr("\nاتصالات Home Assistant: ", "\nHome Assistant connections: ") + (s == null ? tr("الخدمة متوقفة", "service stopped") : String.valueOf(s.clientCount()))
                    + tr("\nتحسين البطارية: ", "\nBattery optimization: ") + (exempt ? tr("متوقف ✓", "off ✓") : tr("يعمل ✗ (أوقفه بالزر أدناه)", "on ✗ (turn it off with the button below)"))
                    + (Compat.needsOverlayPermission() ? tr("\nالظهور فوق التطبيقات: ", "\nDisplay over other apps: ")
                       + (Compat.canOpenFromBackground(LoginActivity.this) ? tr("مسموح ✓", "allowed ✓") : tr("غير مسموح ✗ (اسمح به بالزر أدناه)", "not allowed ✗ (allow it with the button below)")) : ""));
            h.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onDestroy() {
        if (isFinishing() && previewAt == 0) { sessionOpen = false; selSection = 0; }
        h.removeCallbacksAndMessages(null);
        if (Updater.listener == showUpdate) Updater.listener = null;
        super.onDestroy();
    }

    private void submit() {
        final String base = url.getText().toString().trim().replaceAll("/+$", "");
        final String u = user.getText().toString().trim();
        final String pw = pass.getText().toString();
        final String n = name.getText().toString().trim().length() == 0 ? Prefs.DEFAULT_NAME : name.getText().toString().trim();
        final String pgFinal = page.getText().toString().trim();
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            status.setText(tr("العنوان يجب أن يبدأ بـ http://", "The address must start with http://"));
            return;
        }
        if (babyName != null) {
            String bd = birth.getText().toString().trim();
            if (bd.length() > 0 && !bd.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) {
                status.setText(tr("تاريخ الميلاد بهذا الشكل: 2025-01-31", "Write the birth date like this: 2025-01-31"));
                return;
            }
            String bn = babyName.getText().toString().trim();
            Prefs.setBaby(this, bn, bd);
        }
        final boolean nameChanged = !n.equals(Prefs.deviceName(this));
        final boolean urlChanged = !Prefs.origin(base).equals(Prefs.origin(Prefs.baseUrl(this)));

        if (pw.length() == 0 && Prefs.loggedIn(this) && !urlChanged) {
            Prefs.saveSettings(this, base, pgFinal, n);
            done(nameChanged);
            return;
        }
        if (u.length() == 0 || pw.length() == 0) {
            status.setText(tr("اكتب اسم المستخدم وكلمة المرور", "Enter the username and password"));
            return;
        }
        status.setText(tr("جارٍ تسجيل الدخول…", "Signing in…"));
        go.setEnabled(false);
        new Thread(new Runnable() {
            public void run() {
                String err = null, auth = null;
                try { auth = HaAuth.login(base, u, pw); }
                catch (HaAuth.AuthException e) { err = e.getMessage(); }
                catch (Exception e) { err = netError(e); }
                final String fErr = err, fAuth = auth;
                h.post(new Runnable() {
                    public void run() {
                        go.setEnabled(true);
                        if (fErr != null) { status.setText(fErr); return; }
                        Prefs.saveSettings(LoginActivity.this, base, pgFinal, n);
                        Prefs.setAuth(LoginActivity.this, fAuth);
                        pass.setText("");
                        done(nameChanged);
                    }
                });
            }
        }).start();
    }

    private void done(boolean restartService) {
        if (restartService) RoomService.restart(this);
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.reloadPage();
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    private void askBatteryExemption() {
        if (Build.VERSION.SDK_INT < 23) {
            status.setText(tr("أندرويد 5 لا يحتاج هذا الإعداد", "Android 5 does not need this setting"));
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    @SuppressWarnings("deprecation")
    private String wifiIp() {
        String ip = Compat.localIp(this);
        return ip.length() > 0 ? ip : tr("غير متصل بالشبكة", "Not on the network");
    }

    // ------------------------------------------------------------------ tiny UI helpers
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView text(LinearLayout l, String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(INK);
        t.setGravity(Gravity.START);
        t.setPadding(0, dp(6), 0, dp(6));
        l.addView(t);
        return t;
    }

    private EditText field(LinearLayout l, String label, String value, int variation) {
        text(l, label, 15).setTextColor(MUTED);
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(INK);
        e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        GradientDrawable g = round(withAlpha(MUTED, 0x14), dp(12));
        g.setStroke(dp(1), withAlpha(MUTED, 0x44));
        e.setBackground(g);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (Build.VERSION.SDK_INT >= 17) e.setTextDirection(View.TEXT_DIRECTION_LTR);
        l.addView(e);
        return e;
    }

    private Button button(LinearLayout l, String s, View.OnClickListener cl) {
        Button b = newButton();
        b.setText(s);
        b.setOnClickListener(cl);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        l.addView(b, lp);
        return b;
    }
}
