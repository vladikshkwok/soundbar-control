package com.vladikshkwok.soundbarcontrol;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Пульт Samsung HW-Q600F по SPP. Material Design 3 (тёмная тема, бирюзовый акцент):
 * плоские поверхности, карточки, нижняя навигация с индикатором, M3-чипы/свитчи/слайдеры.
 * Логика команд — в {@link SoundbarClient}, протокол подтверждён реверсом прошивки.
 */
public class MainActivity extends Activity {

    // ----- палитра Material 3 (тёмная, сид — бирюзовый) -----
    private static final int SURFACE = 0xFF0F1615;            // фон страницы
    private static final int SURFACE_CARD = 0xFF16211F;       // карточки
    private static final int SURFACE_HIGH = 0xFF1E2B28;       // чипы, поля, неактивный трек свитча
    private static final int SURFACE_HIGHEST = 0xFF2A3734;    // неактивный трек слайдера
    private static final int OUTLINE = 0xFF31403C;            // обводки
    private static final int PRIMARY = 0xFF4FE0CB;
    private static final int ON_PRIMARY = 0xFF003930;
    private static final int PRIMARY_CONTAINER = 0xFF00514A;
    private static final int ON_PRIMARY_CONTAINER = 0xFF7CF9E8;
    private static final int TEXT = 0xFFE3EBE8;
    private static final int TEXT_DIM = 0xFFA6B4B0;
    private static final int TEXT_FAINT = 0xFF75837F;
    private static final int ERROR = 0xFFFFB4AB;
    private static final int ERROR_CONTAINER = 0xFF421B17;
    private static final int SWITCH_THUMB_OFF = 0xFF93A5A1;

    private static final String[] MODES = { "STANDARD", "SURROUND SOUND", "GAME PRO", "ADAPTIVE SOUND", "DTS VIRTUAL:X" };
    private static final int[] MODE_CODES = { 0, 6, 8, 9, 10 };
    private static final String[] MODE_DESCRIPTIONS = {
            "STANDARD — оригинальное звучание без обработки: 2.0 → 2.1, 5.1 → 3.1, Atmos → 3.1.2 (с тылом 5.1 и 5.1.2). Ручной эквалайзер доступен только в этом режиме.",
            "SURROUND SOUND — расширяет звуковую сцену и задействует больше каналов, даже если исходник записан в стерео; каналы 3.1.2 (с тылом 5.1.2). Фильмы, сериалы, музыка с эффектом объёма.",
            "GAME PRO — обработка звука для погружения в игру: пространственные эффекты и чёткое позиционирование звуков; каналы 3.1.2 (с тылом 5.1.2).",
            "ADAPTIVE SOUND — анализирует контент в реальном времени и автоматически адаптирует звуковое поле; каналы 3.1.2 (с тылом 5.1.2). Универсальный режим для фильмов, сериалов и ТВ.",
            "DTS VIRTUAL:X — виртуальное объёмное звучание независимо от исходного формата (обработка, а не декодирование DTS:X); каналы 3.1.2 (с тылом 5.1.2)." };
    private static final String[] EQ_FREQS = { "150 Гц", "300 Гц", "600 Гц", "1,2 кГц", "2,5 кГц", "5 кГц", "10 кГц" };
    private static final String EQ_BANDS_HINT =
            "Семиполосный тембральный эквалайзер (−6…+6 дБ): 150–300 Гц — бас и гулкость, " +
            "600 Гц – 2,5 кГц — середина и разборчивость речи, 5–10 кГц — детализация и «воздух». " +
            "Работает только в режиме STANDARD.";

    /** Пресеты EQ (стартовые, подстройка на слух). */
    private static final String[] EQ_PRESET_NAMES = { "Ровный", "Диалоги", "Кино", "Музыка" };
    private static final int[][] EQ_PRESETS = {
            { 0, 0, 0, 0, 0, 0, 0 },
            { -1, -1, 0, 2, 3, 1, 0 },
            { 2, 1, 0, 0, 1, 2, 3 },
            { 2, 0, -1, 0, 1, 0, 2 } };

    /** Профили-наборы из руководства: режим, центр, верх, тыл, НЧ, ВЧ, сабвуфер, голос, ночь, virtual, DRC. */
    private static final String[] PROFILE_NAMES = { "Кино", "Игры", "Музыка", "Ночной" };
    private static final int[][] PROFILES = {
            { 0, 2, 2, 0, 0, 0, 2, 0, 0, 0, 0 },
            { 8, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0 },
            { 0, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0 },
            { 0, 2, 0, 0, 0, 0, -6, 0, 1, 0, 0 } };

    private static final int ITEM_VOICE = 0, ITEM_NIGHT = 1, ITEM_SYNC = 2,
            ITEM_GROUPING = 3, ITEM_PRIVATE = 4, ITEM_VIRTUAL = 5;

    /**
     * Сервис-монитор (F5 0x47): сколько нажатий «Далее» до пункта теста динамиков.
     * По порядку строк в прошивке: WLS TST, PEQ OFF, BC NUM, F FIX, W FIX,
     * TW BYPASS, MID BYPASS, WF BYPASS, FIX CH, U TST → 9. Проверяется на дисплее саундбара;
     * если не совпало — меню открывается кнопкой «Сервис-меню» и листается вручную.
     */
    private static final int SERVICE_TEST_STEPS = 9;

    /** MAC саундбара (в паре телефон может хранить его под другим именем). */
    // MAC саундбара не фиксирован: определяется по имени (soundbar / q-series / q600)

    /** Пауза между кадрами меню-последовательности, мс. */
    private static final long FRAME_GAP_MS = 60;

    // вкладки нижнего меню
    private static final int TAB_HOME = 0, TAB_EQ = 1, TAB_TONE = 2, TAB_SETTINGS = 3, TAB_LOG = 4;

    private SoundbarClient client;
    private Spinner deviceSpinner;
    private Button connectButton;
    private TextView statusText, statusDetail, logText;
    private TextView statusDot;
    private final List<Button> modeButtons = new ArrayList<>();
    private final List<View> pages = new ArrayList<>();
    private final List<TabItem> tabs = new ArrayList<>();
    private int activeMode = -1;
    private int activeTab = TAB_HOME;
    private SeekBar wooferBar, syncBar;
    private TextView wooferValue, syncValue;
    private final SeekBar[] eqBars = new SeekBar[7];
    private final TextView[] eqValues = new TextView[7];

    private SeekBar trebleBar, bassBar, centerBar, frontTopBar, rearBar;
    private TextView trebleValue, bassValue, centerValue, frontTopValue, rearValue;
    private ToggleSwitch voiceSwitch, nightSwitch, groupingSwitch, privateRearSwitch, virtualSwitch, drcSwitch;
    private final List<TextView> rearCells = new ArrayList<>();
    /** Первый колбэк спиннера приходит сам, без действия пользователя. */
    private boolean firstSpinnerFire = true;
    private boolean rearConnected = true;

    // ----- состояние, которое саундбар не сообщает (приложение держит само) -----
    private int trebleLevel = 0, bassLevel = 0;
    private int centerLevel = 0, frontTopLevel = 0, rearLevel = 0;
    private int syncLevel = 0; // 0..12 (шаг 25 мс, 0..300 мс)

    private volatile boolean sessionRunning;

    /** Элемент нижней навигации: пилюля-индикатор + иконка + подпись. */
    private static class TabItem {
        FrameLayout pill;
        ImageView icon;
        TextView label;
    }

    /**
     * M3-переключатель: трек 52×32 дп, бегунок 16/24 дп. Растягивается по содержимому,
     * а не по высоте строки (в отличие от Switch, который рисует трек на всю высоту View).
     */
    private class ToggleSwitch extends FrameLayout {
        private final GradientDrawable trackBg = new GradientDrawable();
        private final GradientDrawable thumbBg = new GradientDrawable();
        private final View thumb;
        private boolean checked;
        private Runnable onToggle;

        ToggleSwitch() {
            super(MainActivity.this);
            setClickable(true);
            trackBg.setCornerRadius(dp(16));
            trackBg.setColor(SURFACE_HIGH);
            trackBg.setStroke(dp(1), OUTLINE);
            setBackground(trackBg);
            thumb = new View(MainActivity.this);
            thumbBg.setShape(GradientDrawable.OVAL);
            thumbBg.setColor(SWITCH_THUMB_OFF);
            thumb.setBackground(thumbBg);
            addView(thumb, new FrameLayout.LayoutParams(dp(16), dp(16)));
            setOnClickListener(v -> {
                android.util.Log.d("ToggleSwitch", "click, checked=" + checked);
                setChecked(!checked, true);
            });
            applyState(false, false);
        }

        boolean isChecked() {
            return checked;
        }

        void setOnToggle(Runnable r) {
            onToggle = r;
        }

        /** Программная установка без события (например, откат при ошибке). */
        void setChecked(boolean c) {
            setChecked(c, false);
        }

        void setChecked(boolean c, boolean notify) {
            boolean changed = c != checked;
            checked = c;
            applyState(c, changed);
            if (notify && changed && onToggle != null) onToggle.run();
        }

        private void applyState(boolean on, boolean animate) {
            trackBg.setColor(on ? PRIMARY : SURFACE_HIGH);
            trackBg.setStroke(on ? 0 : dp(1), OUTLINE);
            int size = on ? dp(24) : dp(16);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) thumb.getLayoutParams();
            lp.width = size;
            lp.height = size;
            thumbBg.setColor(on ? ON_PRIMARY : SWITCH_THUMB_OFF);
            int from = dp(4);
            int to = on ? dp(52) - size - dp(4) : dp(4);
            lp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            if (animate) {
                final int finalTo = to;
                ValueAnimator a = ValueAnimator.ofInt(lp.leftMargin, finalTo);
                a.setDuration(180);
                a.addUpdateListener(anim -> {
                    FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) thumb.getLayoutParams();
                    l.leftMargin = (Integer) anim.getAnimatedValue();
                    l.rightMargin = dp(52) - l.leftMargin - l.width;
                    thumb.setLayoutParams(l);
                });
                a.start();
            } else {
                lp.leftMargin = to;
                lp.rightMargin = dp(52) - lp.leftMargin - lp.width;
                thumb.setLayoutParams(lp);
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        requestBtPermission();
        log("Приложение готово. Нажмите «Подключить».");
    }

    private void requestBtPermission() {
        String perm = "android.permission.BLUETOOTH_CONNECT";
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { perm }, 1);
        } else {
            setupDeviceSpinner();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == 1) {
            setupDeviceSpinner();
        }
    }

    // ============================ UI ============================

    /** Карточка-секция. */
    private static class Section {
        LinearLayout card, content;
    }

    private Section addSection(LinearLayout parent, int iconRes, String title) {
        return addSection(parent, iconRes, title, null);
    }

    /** Карточка-секция; badge — чип-пометка справа в заголовке (например, «только пульт»). */
    private Section addSection(LinearLayout parent, int iconRes, String title, String badge) {
        Section s = new Section();
        s.card = card();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(PRIMARY);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(20), dp(20)));
        header.addView(icon);
        TextView t = sectionTitle(title);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(12);
        header.addView(t, tp);
        if (badge != null && !badge.isEmpty()) {
            TextView badgeView = chip(badge, 11);
            setChipStyle(badgeView, SURFACE_HIGHEST, TEXT_DIM);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.leftMargin = dp(8);
            header.addView(badgeView, bp);
        }
        s.card.addView(header);
        s.content = new LinearLayout(this);
        s.content.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(12);
        s.card.addView(s.content, cp);
        parent.addView(s.card);
        return s;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SURFACE);
        // отступы под системные панели (status bar / жест-бар)
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            v.setPadding(dp(16), Math.max(dp(16), top + dp(12)), dp(16), Math.max(dp(8), bottom));
            return insets;
        });

        // ----- шапка: иконка + заголовок + статус-чип -----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_bluetooth);
        logo.setColorFilter(PRIMARY);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(26), dp(26));
        lp.rightMargin = dp(12);
        header.addView(logo, lp);
        TextView title = new TextView(this);
        title.setText("HW-Q600F");
        title.setTextSize(22);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        statusText = chip("Отключено", 12);
        setChipStyle(statusText, SURFACE_HIGH, TEXT_DIM);
        header.addView(statusText);
        root.addView(header);

        TextView subtitle = new TextView(this);
        subtitle.setText("Bluetooth-пульт саундбара");
        subtitle.setTextSize(12);
        subtitle.setTextColor(TEXT_DIM);
        subtitle.setPadding(dp(2), dp(4), 0, dp(12));
        root.addView(subtitle);

        // ----- карточка подключения -----
        LinearLayout conn = card();
        LinearLayout connRow = new LinearLayout(this);
        connRow.setOrientation(LinearLayout.HORIZONTAL);
        connRow.setGravity(Gravity.CENTER_VERTICAL);
        deviceSpinner = new Spinner(this);
        connRow.addView(deviceSpinner, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        connectButton = pillButton("Подключить", true);
        connectButton.setOnClickListener(v -> connect());
        LinearLayout.LayoutParams cb = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cb.leftMargin = dp(12);
        connRow.addView(connectButton, cb);
        conn.addView(connRow);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = dot(TEXT_FAINT);
        statusRow.addView(statusDot);
        statusDetail = new TextView(this);
        statusDetail.setText("");
        statusDetail.setTextSize(12);
        statusDetail.setTextColor(TEXT_DIM);
        statusDetail.setPadding(dp(8), 0, 0, 0);
        statusRow.addView(statusDetail);
        conn.addView(statusRow, rowParams(dp(12)));
        root.addView(conn);

        // ----- контент (страницы) -----
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setSmoothScrollingEnabled(true);
        LinearLayout pagesRoot = new LinearLayout(this);
        pagesRoot.setOrientation(LinearLayout.VERTICAL);
        pagesRoot.setPadding(0, dp(12), 0, dp(12));
        scroll.addView(pagesRoot);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, sp);

        // ----- нижняя навигация (M3 Navigation Bar) -----
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setBackgroundColor(SURFACE_CARD);
        int[] tabIcons = { R.drawable.ic_home, R.drawable.ic_equalizer, R.drawable.ic_tune,
                R.drawable.ic_settings, R.drawable.ic_notes };
        String[] tabTitles = { "Главная", "Эквалайзер", "Тон/каналы", "Настройки", "Журнал" };
        int[] tabPages = { TAB_HOME, TAB_EQ, TAB_TONE, TAB_SETTINGS, TAB_LOG };
        for (int i = 0; i < tabTitles.length; i++) {
            final int tab = tabPages[i];
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setForeground(new RippleDrawable(
                    ColorStateList.valueOf(0x0FFFFFFF), null, null));
            item.setPadding(dp(2), dp(10), dp(2), dp(10));
            item.setOnClickListener(v -> selectTab(tab));

            TabItem ti = new TabItem();
            ti.pill = new FrameLayout(this);
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setCornerRadius(dp(16));
            pillBg.setColor(Color.TRANSPARENT);
            ti.pill.setBackground(pillBg);
            ti.icon = new ImageView(this);
            ti.icon.setImageResource(tabIcons[i]);
            ti.icon.setColorFilter(TEXT_DIM);
            ti.pill.addView(ti.icon, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            LinearLayout.LayoutParams pillParams = new LinearLayout.LayoutParams(dp(56), dp(32));
            item.addView(ti.pill, pillParams);

            ti.label = new TextView(this);
            ti.label.setText(tabTitles[i]);
            ti.label.setTextSize(12);
            ti.label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            ti.label.setTextColor(TEXT_DIM);
            ti.label.setGravity(Gravity.CENTER);
            ti.label.setSingleLine(true);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(4);
            item.addView(ti.label, llp);

            bottomBar.addView(item, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            tabs.add(ti);
        }
        root.addView(bottomBar);

        // ================= СТРАНИЦА: ГЛАВНАЯ =================
        LinearLayout home = new LinearLayout(this);
        home.setOrientation(LinearLayout.VERTICAL);
        pages.add(home);

        Section modeSec = addSection(home, R.drawable.ic_surround_sound, "Режим звука");
        // каждый режим — своя кнопка и своё описание под ней
        for (int i = 0; i < MODES.length; i++) {
            final int idx = i;
            Button b = pillButton(MODES[i], false);
            b.setTextSize(13);
            b.setPadding(dp(14), dp(8), dp(14), dp(8));
            final int code = MODE_CODES[idx];
            b.setOnClickListener(v -> setMode(code, idx));
            modeButtons.add(b);
            modeSec.content.addView(b, rowParams(dp(10)));
            modeSec.content.addView(hint(MODE_DESCRIPTIONS[i]), rowParams(dp(4)));
        }

        // профили — отдельная секция, не склеена с режимами
        Section profSec = addSection(home, R.drawable.ic_tune, "Профили");
        profSec.content.addView(hint("Стартовые наборы из руководства: отправят режим, каналы, тон, сабвуфер и тумблеры одной цепочкой. Дальше подстройте на слух."));
        int[][] profRows = { { 0, 1 }, { 2, 3 } };
        for (int r = 0; r < profRows.length; r++) {
            LinearLayout profRow = new LinearLayout(this);
            profRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int k = 0; k < profRows[r].length; k++) {
                final int pi = profRows[r][k];
                Button b = pillButton(PROFILE_NAMES[pi], false);
                b.setTextSize(13);
                b.setPadding(dp(14), dp(8), dp(14), dp(8));
                b.setOnClickListener(v -> applyProfile(pi));
                LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (k > 0) pb.leftMargin = dp(8);
                profRow.addView(b, pb);
            }
            profSec.content.addView(profRow, rowParams(r == 0 ? dp(10) : dp(8)));
        }

        Section wooferSec = addSection(home, R.drawable.ic_speaker, "Сабвуфер");
        wooferSec.content.addView(hint("Громкость сабвуфера. −12 — минимум, 0 — стандарт, +6 — максимум; между −12 и −6 промежуточных уровней нет. На саундбаре центром качельки WOOFER сбрасывается в 0."));
        wooferBar = styledBar(-12, 6, 0, (v, commit) -> {
            // между −12 и −6 промежуточных уровней у саундбара нет — притягиваем к −12
            int eff = v <= -7 ? -12 : v;
            if (eff != v) wooferBar.setProgress(eff + 12);
            wooferValue.setText(wooferLabel(eff));
            if (commit && client != null && client.isConnected()) client.setWoofer(eff);
        });
        wooferValue = chip("0 дБ", 13);
        wooferSec.content.addView(verticalBarRow("Уровень", wooferBar, wooferValue), rowParams(dp(8)));

        Section syncSec = addSection(home, R.drawable.ic_timer, "Синхронизация", "только пульт");
        syncSec.content.addView(hint("Задержка звука относительно видео: 0–300 мс, шаг 25. Увеличивайте, если звук опережает картинку. Не работает в режимах BT и USB."));
        syncBar = styledBar(0, 12, 0, (v, commit) -> {
            syncValue.setText((v * 25) + " мс");
            if (commit) sendSync(v);
        });
        syncValue = chip("0 мс", 13);
        syncSec.content.addView(verticalBarRow("Задержка", syncBar, syncValue), rowParams(dp(8)));

        // ================= СТРАНИЦА: ЭКВАЛАЙЗЕР =================
        LinearLayout eqPage = new LinearLayout(this);
        eqPage.setOrientation(LinearLayout.VERTICAL);
        pages.add(eqPage);
        Section eqSec = addSection(eqPage, R.drawable.ic_equalizer, "Эквалайзер");
        eqSec.content.addView(hint(EQ_BANDS_HINT));
        LinearLayout eqPresetRow = new LinearLayout(this);
        eqPresetRow.setOrientation(LinearLayout.VERTICAL);
        int[][] eqPresetRows = { { 0, 1 }, { 2, 3 } };
        for (int r = 0; r < eqPresetRows.length; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int k = 0; k < eqPresetRows[r].length; k++) {
                final int pi = eqPresetRows[r][k];
                Button b = pillButton(EQ_PRESET_NAMES[pi], false);
                b.setTextSize(13);
                b.setPadding(dp(14), dp(8), dp(14), dp(8));
                b.setOnClickListener(v -> applyEqPreset(pi));
                LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (k > 0) pb.leftMargin = dp(8);
                row.addView(b, pb);
            }
            eqPresetRow.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        eqSec.content.addView(eqPresetRow, rowParams(dp(8)));
        for (int i = 0; i < 7; i++) {
            final int idx = i;
            eqValues[i] = chip("0", 13);
            eqSec.content.addView(verticalBarRow(EQ_FREQS[i], eqBars[i] = styledBar(-6, 6, 0, (v, commit) -> {
                eqValues[idx].setText(fmtLevel(v));
                if (commit) sendEq();
            }), eqValues[i]), rowParams(i == 0 ? dp(8) : dp(14)));
        }
        Button eqReset = pillButton("Сбросить в 0", false);
        eqReset.setOnClickListener(v -> {
            for (int i = 0; i < 7; i++) {
                eqBars[i].setProgress(6);
                eqValues[i].setText("0");
            }
            sendEq();
        });
        LinearLayout eqBtnRow = new LinearLayout(this);
        eqBtnRow.setGravity(Gravity.END);
        eqBtnRow.addView(eqReset);
        eqSec.content.addView(eqBtnRow, rowParams(dp(14)));

        // ================= СТРАНИЦА: ТОН/КАНАЛЫ =================
        LinearLayout tonePage = new LinearLayout(this);
        tonePage.setOrientation(LinearLayout.VERTICAL);
        pages.add(tonePage);

        Section mapSec = addSection(tonePage, R.drawable.ic_speaker_group, "Схема динамиков");
        mapSec.content.addView(hint("Какой динамик за что отвечает: «атмосфера» — верхний фронт для Atmos-эффектов, «тыл» — задние колонки. Без тыловых колонок тыл не звучит. Тап по динамику — сервисный тест (SPEAKER UNIT TEST): шум идёт по динамикам по очереди, на дисплее саундбара видно, какой звучит. Если тест не тот — листай сервис-меню кнопками ниже и запускай вручную: кнопки эмулируют нажатия пульта, прямого SPP-команды для теста нет."));
        GridLayout mapGrid = new GridLayout(this);
        mapGrid.setColumnCount(3);
        String[][] mapRows = {
                { "ФРОНТ L", "ЦЕНТР", "ФРОНТ R" },
                { "АТМОС L", "САБВУФЕР", "АТМОС R" },
                { "ТЫЛ L", "", "ТЫЛ R" } };
        for (int r = 0; r < mapRows.length; r++) {
            for (int c = 0; c < mapRows[r].length; c++) {
                if (mapRows[r][c].isEmpty()) {
                    View spacer = new View(this);
                    mapGrid.addView(spacer, mapCellParams());
                    continue;
                }
                TextView cell = mapCell(mapRows[r][c]);
                if (mapRows[r][c].startsWith("ТЫЛ")) {
                    rearCells.add(cell);
                    cell.setAlpha(rearConnected ? 1f : 0.35f);
                }
                cell.setOnClickListener(v -> testSpeaker());
                mapGrid.addView(cell, mapCellParams());
            }
        }
        mapSec.content.addView(mapGrid, rowParams(dp(8)));
        Button rearToggle = pillButton(rearConnected ? "Тыл: подключены" : "Тыл: нет", false);
        rearToggle.setOnClickListener(v -> {
            rearConnected = !rearConnected;
            rearToggle.setText(rearConnected ? "Тыл: подключены" : "Тыл: нет");
            for (TextView t : rearCells) t.setAlpha(rearConnected ? 1f : 0.35f);
        });
        LinearLayout mapBtnRow = new LinearLayout(this);
        mapBtnRow.setGravity(Gravity.END);
        mapBtnRow.addView(rearToggle);
        mapSec.content.addView(mapBtnRow, rowParams(dp(8)));
        // Ручное управление сервис-меню: пункт теста ищем по дисплею саундбара.
        Button svcOpen = pillButton("Сервис", false);
        svcOpen.setOnClickListener(v -> runSession("Сервис-меню открыто", () -> frame(() -> client.openServiceMonitor())));
        Button svcNext = pillButton("Далее", false);
        svcNext.setOnClickListener(v -> runSession("Сервис-меню: следующий пункт", () -> frame(() -> client.navNext())));
        Button svcRun = pillButton("Запустить", true);
        svcRun.setOnClickListener(v -> runSession("Запуск пункта сервис-меню", () -> {
            frame(() -> client.adjustUp());
            frame(() -> client.sendEnter());
        }));
        LinearLayout svcRow = new LinearLayout(this);
        LinearLayout.LayoutParams svcParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        svcParams.setMargins(dp(3), 0, dp(3), 0);
        svcRow.addView(svcOpen, svcParams);
        svcRow.addView(svcNext, svcParams);
        svcRow.addView(svcRun, svcParams);
        mapSec.content.addView(svcRow, rowParams(dp(8)));

        Section toneSec = addSection(tonePage, R.drawable.ic_tune, "Тон", "только пульт");
        toneSec.content.addView(hint("Общий баланс частот: ВЧ — яркость и детализация, НЧ — басовитость. −6…+6 дБ. НЧ (BASS) — тональный баланс низов, а не громкость сабвуфера (она отдельно, на «Главной»)."));
        trebleBar = styledBar(-6, 6, 0, (v, commit) -> {
            trebleValue.setText(fmtLevel(v));
            if (commit) sendTone(true, v);
        });
        trebleValue = chip("0", 13);
        toneSec.content.addView(verticalBarRow("ВЧ (TREBLE)", trebleBar, trebleValue), rowParams(dp(8)));
        bassBar = styledBar(-6, 6, 0, (v, commit) -> {
            bassValue.setText(fmtLevel(v));
            if (commit) sendTone(false, v);
        });
        bassValue = chip("0", 13);
        toneSec.content.addView(verticalBarRow("НЧ (BASS)", bassBar, bassValue), rowParams(dp(14)));

        Section chSec = addSection(tonePage, R.drawable.ic_speaker_group, "Уровень каналов", "только пульт");
        chSec.content.addView(hint("Громкость отдельных динамиков. Центр — голоса и диалоги; атмосфера (верх) — верхний фронт для Atmos-эффектов; тыл — surround-каналы. −6…+6 дБ."));
        centerBar = styledBar(-6, 6, 0, (v, commit) -> {
            centerValue.setText(fmtLevel(v));
            if (commit) sendChLevel(0, v);
        });
        centerValue = chip("0", 13);
        chSec.content.addView(verticalBarRow("Центр", centerBar, centerValue), rowParams(dp(8)));
        frontTopBar = styledBar(-6, 6, 0, (v, commit) -> {
            frontTopValue.setText(fmtLevel(v));
            if (commit) sendChLevel(1, v);
        });
        frontTopValue = chip("0", 13);
        chSec.content.addView(verticalBarRow("Атмосфера (верх)", frontTopBar, frontTopValue), rowParams(dp(14)));
        rearBar = styledBar(-6, 6, 0, (v, commit) -> {
            rearValue.setText(fmtLevel(v));
            if (commit) sendChLevel(2, v);
        });
        rearValue = chip("0", 13);
        chSec.content.addView(verticalBarRow("Тыл (если есть)", rearBar, rearValue), rowParams(dp(14)));

        // ================= СТРАНИЦА: НАСТРОЙКИ =================
        LinearLayout settingsPage = new LinearLayout(this);
        settingsPage.setOrientation(LinearLayout.VERTICAL);
        pages.add(settingsPage);
        Section togglesSec = addSection(settingsPage, R.drawable.ic_settings, "Настройки звука", "только пульт");
        voiceSwitch = toggleRow(togglesSec.content, "Улучшение голоса",
                "Делает речь в фильмах и сериалах разборчивее — голоса слышнее на фоне музыки и эффектов.", ITEM_VOICE);
        nightSwitch = toggleRow(togglesSec.content, "Ночной режим",
                "Понижает общую громкость, сохраняя чёткость диалогов — удобно смотреть вечером, не мешая другим.", ITEM_NIGHT);
        groupingSwitch = toggleRow(togglesSec.content, "Группировка звука",
                "Основной блок и тыловые колонки играют весь звук целиком вместо surround-распределения — для музыки в большом помещении. Все режимы звучат одинаково. Требуются тыловые колонки.", ITEM_GROUPING);
        privateRearSwitch = toggleRow(togglesSec.content, "Приватный тыл",
                "Звук идёт только из тыловых колонок: основной саундбар и сабвуфер замолкают. Режимы звука не влияют. Работает только с подключёнными тыловыми колонками, отключается при Q-Symphony.", ITEM_PRIVATE);
        virtualSwitch = toggleRow(togglesSec.content, "Dolby Virtual",
                "Дополнительная виртуализация Dolby — более широкая звуковая сцена. Не путать с режимом DTS VIRTUAL:X. Не работает в режимах BT и USB.", ITEM_VIRTUAL);

        LinearLayout drcCol = new LinearLayout(this);
        drcCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout drcRow = new LinearLayout(this);
        drcRow.setOrientation(LinearLayout.HORIZONTAL);
        drcRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView drcLabel = new TextView(this);
        drcLabel.setText("DRC");
        drcLabel.setTextSize(14);
        drcLabel.setTextColor(TEXT);
        drcRow.addView(drcLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView drcTag = chip("SPP", 10);
        setChipStyle(drcTag, SURFACE_HIGHEST, TEXT_DIM);
        LinearLayout.LayoutParams dtp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dtp.rightMargin = dp(8);
        drcRow.addView(drcTag, dtp);
        drcSwitch = new ToggleSwitch();
        drcSwitch.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(32)));
        drcSwitch.setOnToggle(() -> {
            if (client == null || !client.isConnected()) {
                drcSwitch.setChecked(!drcSwitch.isChecked());
                toast("Сначала подключитесь");
                return;
            }
            client.setDrc(drcSwitch.isChecked());
            log("DRC: " + (drcSwitch.isChecked() ? "вкл" : "выкл"));
        });
        drcRow.addView(drcSwitch);
        drcCol.addView(drcRow);
        drcCol.addView(hint("Уменьшает разницу между громкими и тихими звуками в дорожках Dolby Digital и DTS. Samsung предупреждает: при включении возможны небольшие искажения. На саундбаре переключается удержанием SOUND MODE более 5 сек при выключенном саундбаре. Это единственная настройка страницы, которая управляется напрямую по Bluetooth (кадр EE 13); остальные — эмуляция кнопок пульта."), rowParams(dp(2)));
        togglesSec.content.addView(drcCol, rowParams(dp(8)));

        // ================= СТРАНИЦА: ЖУРНАЛ =================
        LinearLayout logPage = new LinearLayout(this);
        logPage.setOrientation(LinearLayout.VERTICAL);
        pages.add(logPage);
        Section logSec = addSection(logPage, R.drawable.ic_notes, "Журнал");
        Button scanBtn = pillButton("Скан команд EE 1…36", false);
        scanBtn.setOnClickListener(v -> scanCommands());
        Button reset13 = pillButton("13 → 0", false);
        reset13.setOnClickListener(v -> {
            if (client != null && client.isConnected()) {
                client.send(new byte[]{(byte) 0xFF, (byte) 0xEE, 0x05, 0x13, 0, 0, 0, 0, 0});
                log("Отправлено: EE 13 → 0");
            }
        });
        LinearLayout scanRow = new LinearLayout(this);
        scanRow.setGravity(Gravity.END);
        scanRow.addView(reset13);
        scanRow.addView(scanBtn);
        logSec.content.addView(scanRow, rowParams(dp(8)));
        logText = new TextView(this);
        logText.setTextSize(12);
        logText.setTextColor(TEXT_DIM);
        logText.setLineSpacing(dp(3), 1f);
        logText.setTextIsSelectable(true);
        logSec.content.addView(logText);

        // показать первую страницу
        for (int i = 0; i < pages.size(); i++) {
            pagesRoot.addView(pages.get(i));
            pages.get(i).setVisibility(i == TAB_HOME ? View.VISIBLE : View.GONE);
        }
        selectTab(TAB_HOME);
        highlightModes(); // до подключения все чипы режимов — контурные
        return root;
    }

    private void selectTab(int tab) {
        activeTab = tab;
        for (int i = 0; i < pages.size(); i++) {
            pages.get(i).setVisibility(i == tab ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < tabs.size(); i++) {
            TabItem t = tabs.get(i);
            boolean active = i == tab;
            ((GradientDrawable) t.pill.getBackground()).setColor(
                    active ? PRIMARY_CONTAINER : Color.TRANSPARENT);
            t.icon.setColorFilter(active ? ON_PRIMARY_CONTAINER : TEXT_DIM);
            t.label.setTextColor(active ? TEXT : TEXT_DIM);
        }
    }

    // ---------- примитивы стиля ----------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(SURFACE_CARD);
        bg.setStroke(dp(1), OUTLINE);
        c.setBackground(bg);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(12);
        c.setLayoutParams(p);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    private TextView sectionTitle(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(TEXT);
        t.setLetterSpacing(0.01f);
        return t;
    }

    private TextView hint(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(TEXT_DIM);
        t.setLineSpacing(dp(2), 1f);
        return t;
    }

    /** M3 Slider: трек 4 дп (неактивный — surfaceContainerHighest), активный и бегунок — primary. */
    private SeekBar styledBar(int min, int max, int initial, OnValueChange l) {
        SeekBar b = new SeekBar(this);
        b.setMax(max - min);
        b.setProgress(initial - min);

        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(SURFACE_HIGHEST);
        trackBg.setCornerRadius(dp(2));
        InsetDrawable bgInset = new InsetDrawable(trackBg, dp(2), dp(8), dp(2), dp(8));

        GradientDrawable progressGrad = new GradientDrawable();
        progressGrad.setColor(PRIMARY);
        progressGrad.setCornerRadius(dp(2));
        ClipDrawable clip = new ClipDrawable(progressGrad, Gravity.LEFT, ClipDrawable.HORIZONTAL);
        InsetDrawable progInset = new InsetDrawable(clip, dp(2), dp(8), dp(2), dp(8));

        LayerDrawable layers = new LayerDrawable(new Drawable[] { bgInset, progInset });
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        b.setProgressDrawable(layers);

        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(PRIMARY);
        thumb.setSize(dp(20), dp(20));
        b.setThumb(thumb);
        b.setThumbOffset(0);
        b.setSplitTrack(false);
        b.setBackground(null);
        b.setPadding(dp(10), dp(10), dp(10), dp(10));

        b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                l.on(min + progress, false);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                l.on(min + s.getProgress(), true);
            }
        });
        return b;
    }

    /** M3 Button: filled (primary) или tonal (primaryContainer), скругление — пилюля. */
    private Button pillButton(String text, boolean filled) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(24));
        if (filled) {
            g.setColor(PRIMARY);
            b.setTextColor(ON_PRIMARY);
        } else {
            g.setColor(PRIMARY_CONTAINER);
            b.setTextColor(ON_PRIMARY_CONTAINER);
        }
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1FFFFFFF), g, null));
        b.setPadding(dp(20), dp(10), dp(20), dp(10));
        b.setStateListAnimator(null);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        return b;
    }

    private TextView chip(String text, int textSize) {
        TextView t = new TextView(this);
        t.setTextSize(textSize);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(8));
        g.setColor(SURFACE_HIGH);
        t.setBackground(g);
        t.setTextColor(TEXT);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(40));
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
    }

    private void setChipStyle(TextView t, int bg, int fg) {
        ((GradientDrawable) t.getBackground()).setColor(bg);
        t.setTextColor(fg);
    }

    private TextView dot(int color) {
        TextView d = new TextView(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setSize(dp(10), dp(10));
        d.setBackground(g);
        d.setText(" ");
        d.setTextSize(6);
        return d;
    }

    /** Строка: метка слева, чип-значение справа, под ними — ползунок. */
    private LinearLayout verticalBarRow(String label, SeekBar bar, TextView value) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(14);
        t.setTextColor(TEXT);
        top.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(value, chipRowParams());
        wrap.addView(top);
        wrap.addView(bar, rowParams(dp(4)));
        return wrap;
    }

    /** Строка переключателя: метка + свитч, под ними — описание режима. */
    private ToggleSwitch toggleRow(LinearLayout parent, String label, String description, int item) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(14);
        t.setTextColor(TEXT);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ToggleSwitch s = new ToggleSwitch();
        s.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(32)));
        s.setOnToggle(() -> sendToggle(item, s.isChecked()));
        row.addView(s);
        col.addView(row);
        col.addView(hint(description), rowParams(dp(2)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(8);
        parent.addView(col, p);
        return s;
    }

    private LinearLayout.LayoutParams rowParams(int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = topMargin;
        return p;
    }

    private LinearLayout.LayoutParams chipRowParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.leftMargin = dp(8);
        return p;
    }

    private interface OnValueChange {
        void on(int value, boolean committed);
    }

    // ============================ команды ============================

    private void setMode(int code, int modeIdx) {
        if (client != null && client.isConnected()) client.setMode(code);
        activeMode = code;
        highlightModes();
        log("Режим: " + MODES[modeIdx]);
    }

    /** M3 filter chips: выбранный — primaryContainer + галочка; обычный — контур. */
    private void highlightModes() {
        for (int i = 0; i < modeButtons.size(); i++) {
            Button b = modeButtons.get(i);
            boolean active = MODE_CODES[i] == activeMode;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(10));
            if (active) {
                g.setColor(PRIMARY_CONTAINER);
                b.setTextColor(ON_PRIMARY_CONTAINER);
            } else {
                g.setColor(Color.TRANSPARENT);
                g.setStroke(dp(1), OUTLINE);
                b.setTextColor(TEXT_DIM);
            }
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1FFFFFFF), g, null));
            if (active) {
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_check, 0, 0, 0);
                b.setCompoundDrawablePadding(dp(6));
                Drawable d = b.getCompoundDrawablesRelative()[0];
                if (d != null) d.setTint(ON_PRIMARY_CONTAINER);
            } else {
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
            }
        }
    }

    private int modeIndexOf(int code) {
        for (int i = 0; i < MODE_CODES.length; i++) if (MODE_CODES[i] == code) return i;
        return 0;
    }

    private String fmtLevel(int v) {
        if (v > 0) return "+" + v;
        if (v < 0) return "−" + (-v);
        return "0";
    }

    private String wooferLabel(int level) {
        return fmtLevel(level) + " дБ";
    }

    private void sendEq() {
        if (client == null || !client.isConnected()) return;
        byte[] payload = new byte[5];
        for (int i = 0; i < 7; i++) {
            int nibble = eqBars[i].getProgress(); // 0..12 = level+6
            if (i % 2 == 0) payload[i / 2] |= (byte) (nibble << 4);
            else payload[i / 2] |= (byte) nibble;
        }
        client.sendEq(payload);
    }

    /** Меню-последовательность: кадры с паузами, в фоновом потоке. */
    private void runSession(String title, Runnable steps) {
        if (client == null || !client.isConnected()) return;
        if (sessionRunning) {
            log("Идёт предыдущая команда, подождите…");
            return;
        }
        sessionRunning = true;
        Thread t = new Thread(() -> {
            try {
                steps.run();
                log(title + ": отправлено");
            } finally {
                sessionRunning = false;
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void frame(Runnable send) {
        send.run();
        try {
            Thread.sleep(FRAME_GAP_MS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** TONE: открыть страницу, выбрать полосу, шагнуть значение, подтвердить. */
    private void sendTone(boolean treble, int target) {
        // текущее значение снимаем до кадров: поллинг состояния его не меняет,
        // а присваивание ниже гнало бы фоновый поток (diff всегда 0)
        final int current = treble ? trebleLevel : bassLevel;
        runSession("Тон " + (treble ? "ВЧ" : "НЧ") + " → " + fmtLevel(target), () -> toneFrames(treble, current, target));
        if (treble) trebleLevel = target; else bassLevel = target;
    }

    /** Кадры TONE без обёртки (для профилей); вызывать в фоновом потоке сессии. */
    private void toneFrames(boolean treble, int current, int target) {
        int band = treble ? 0 : 1;
        frame(() -> client.openTone());
        for (int i = 0; i < band; i++) {
            frame(() -> client.navPrev()); // 0x42 = следующая полоса
        }
        int diff = target - current;
        for (int i = 0; i < Math.abs(diff); i++) {
            if (diff > 0) frame(() -> client.adjustUp());
            else frame(() -> client.adjustDown());
        }
        frame(() -> client.sendEnter());
    }

    /** CH LEVEL: полосы страницы — CENTER (0), FRONT TOP (1), REAR (2); шаг = 1 дБ. */
    private void sendChLevel(int band, int target) {
        String[] names = { "Центр", "Атмосфера", "Тыл" };
        // текущее значение снимаем до кадров — см. комментарий в sendTone
        final int current = band == 0 ? centerLevel : band == 1 ? frontTopLevel : rearLevel;
        runSession("Уровень " + names[band] + " → " + fmtLevel(target), () -> chFrames(band, current, target));
        if (band == 0) centerLevel = target;
        else if (band == 1) frontTopLevel = target;
        else rearLevel = target;
    }

    /** Кадры CH LEVEL без обёртки (для профилей); вызывать в фоновом потоке сессии. */
    private void chFrames(int band, int current, int target) {
        frame(() -> client.openChLevel());
        for (int i = 0; i < band; i++) {
            frame(() -> client.navPrev());
        }
        int diff = target - current;
        for (int i = 0; i < Math.abs(diff); i++) {
            if (diff > 0) frame(() -> client.adjustUp());
            else frame(() -> client.adjustDown());
        }
        frame(() -> client.sendEnter());
    }

    /** SYNC: через меню настроек — уровень 0..12 → 0..300 мс. */
    private void sendSync(int target) {
        int current = syncLevel;
        runSession("SYNC → " + (target * 25) + " мс", () -> {
            frame(() -> client.openSettings());
            frame(() -> client.navNext());
            frame(() -> client.navNext());
            frame(() -> client.adjustUp()); // заголовок → строка значения
            int diff = target - current;
            for (int i = 0; i < Math.abs(diff); i++) {
                if (diff > 0) frame(() -> client.adjustUp());
                else frame(() -> client.adjustDown());
            }
            frame(() -> client.sendEnter());
        });
        syncLevel = target;
    }

    /** Переключатель: меню настроек → пункт → строка значения → флип → Enter. */
    private void sendToggle(int item, boolean checked) {
        runSession(toggleName(item) + " → " + (checked ? "ON" : "OFF"), () -> toggleFrames(item, checked));
    }

    /**
     * Тап по динамику на схеме: сервис-монитор → пункт теста динамиков → запуск.
     * Сам тест прошивки идёт по динамикам по очереди (FRONT L → FRONT R → MID…),
     * на дисплее саундбара видно текущий динамик.
     */
    private void testSpeaker() {
        runSession("Тест динамиков запущен", () -> {
            frame(() -> client.openServiceMonitor());
            for (int i = 0; i < SERVICE_TEST_STEPS; i++) {
                frame(() -> client.navNext());
            }
            frame(() -> client.adjustUp());
            frame(() -> client.sendEnter());
        });
    }

    /**
     * Скан неизвестных EE-команд (1…36, кроме 1/2 — запрос состояния и 4/5/6 —
     * режим/саб/EQ): на каждую отвечающую команду саундбар пришлёт кадр или
     * изменит состояние — по журналу найдём коды тона/каналов/тумблеров.
     */
    private void scanCommands() {
        if (client == null || !client.isConnected()) {
            log("Скан: нет соединения");
            return;
        }
        if (sessionRunning) {
            log("Идёт предыдущая команда, подождите…");
            return;
        }
        sessionRunning = true;
        Thread t = new Thread(() -> {
            try {
                log("=== СКАН EE-КОМАНД НАЧАТ ===");
                int[] probes = {1, 0x0B, 0x64};
                for (int cmd = 1; cmd <= 0x24; cmd++) {
                    if (cmd == 1 || cmd == 2 || cmd == 4 || cmd == 5 || cmd == 6
                            || cmd == 0x14 || cmd == 0x15) {
                        continue;
                    }
                    for (int p : probes) {
                        log(">>> скан: команда " + cmd + " payload " + p);
                        client.send(new byte[]{(byte) 0xFF, (byte) 0xEE, 0x05, (byte) cmd,
                                (byte) p, 0, 0, 0, 0});
                        try {
                            Thread.sleep(350);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
                log("=== СКАН ЗАВЕРШЁН ===");
            } finally {
                sessionRunning = false;
            }
        });
        t.start();
    }

    private String toggleName(int item) {
        String[] names = { "VOICE ENHANCE", "NIGHT MODE", "SYNC", "SOUND GROUPING", "PRIVATE REAR", "VIRTUAL" };
        return names[item];
    }

    /** Кадры переключателя без обёртки (для профилей); вызывать в фоновом потоке сессии. */
    private void toggleFrames(int item, boolean checked) {
        frame(() -> client.openSettings());
        for (int i = 0; i < item; i++) {
            frame(() -> client.navNext());
        }
        frame(() -> client.adjustUp()); // заголовок → строка значения
        frame(() -> client.adjustUp()); // переключить
        frame(() -> client.sendEnter());
    }

    /** Профиль-набор: режим + каналы + тон + сабвуфер + тумблеры + DRC одной сессией кадров. */
    private void applyProfile(int p) {
        final int[] s = PROFILES[p];
        // текущие уровни снимаем до кадров — иначе гонка с присваиванием ниже
        final int curCenter = centerLevel, curFrontTop = frontTopLevel, curRear = rearLevel;
        final int curBass = bassLevel, curTreble = trebleLevel;
        runSession("Профиль: " + PROFILE_NAMES[p], () -> {
            frame(() -> client.setMode(s[0]));
            chFrames(0, curCenter, s[1]);
            chFrames(1, curFrontTop, s[2]);
            chFrames(2, curRear, s[3]);
            toneFrames(true, curTreble, s[5]);
            toneFrames(false, curBass, s[4]);
            frame(() -> client.setWoofer(s[6]));
            if (voiceSwitch.isChecked() != (s[7] == 1)) toggleFrames(ITEM_VOICE, s[7] == 1);
            if (nightSwitch.isChecked() != (s[8] == 1)) toggleFrames(ITEM_NIGHT, s[8] == 1);
            if (virtualSwitch.isChecked() != (s[9] == 1)) toggleFrames(ITEM_VIRTUAL, s[9] == 1);
            if (drcSwitch.isChecked() != (s[10] == 1)) {
                frame(() -> client.setDrc(s[10] == 1));
            }
        });
        // состояние и UI сразу — саундбар догонит кадрами
        activeMode = s[0];
        highlightModes();
        centerLevel = s[1];
        frontTopLevel = s[2];
        rearLevel = s[3];
        bassLevel = s[4];
        trebleLevel = s[5];
        centerBar.setProgress(s[1] + 6);
        centerValue.setText(fmtLevel(s[1]));
        frontTopBar.setProgress(s[2] + 6);
        frontTopValue.setText(fmtLevel(s[2]));
        rearBar.setProgress(s[3] + 6);
        rearValue.setText(fmtLevel(s[3]));
        bassBar.setProgress(s[4] + 6);
        bassValue.setText(fmtLevel(s[4]));
        trebleBar.setProgress(s[5] + 6);
        trebleValue.setText(fmtLevel(s[5]));
        int eff = s[6] <= -7 ? -12 : s[6];
        wooferBar.setProgress(eff + 12);
        wooferValue.setText(wooferLabel(eff));
        voiceSwitch.setChecked(s[7] == 1, false);
        nightSwitch.setChecked(s[8] == 1, false);
        virtualSwitch.setChecked(s[9] == 1, false);
        drcSwitch.setChecked(s[10] == 1, false);
        log("Профиль " + PROFILE_NAMES[p] + " применён");
    }

    /** Пресет EQ: выставить полосы и отправить одним кадром. */
    private void applyEqPreset(int p) {
        for (int i = 0; i < 7; i++) {
            eqBars[i].setProgress(EQ_PRESETS[p][i] + 6);
            eqValues[i].setText(fmtLevel(EQ_PRESETS[p][i]));
        }
        sendEq();
        log("EQ-пресет: " + EQ_PRESET_NAMES[p]
                + (activeMode != 0 ? " (полосы работают только в режиме STANDARD)" : ""));
    }

    /** Ячейка схемы динамиков: скруглённая плашка с подписью. */
    private TextView mapCell(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(11);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(TEXT_DIM);
        GradientDrawable g = new GradientDrawable();
        g.setColor(SURFACE_HIGH);
        g.setCornerRadius(dp(8));
        g.setStroke(dp(1), OUTLINE);
        t.setBackground(g);
        t.setPadding(dp(6), dp(10), dp(6), dp(10));
        return t;
    }

    private GridLayout.LayoutParams mapCellParams() {
        GridLayout.LayoutParams p = new GridLayout.LayoutParams();
        p.width = 0;
        p.height = GridLayout.LayoutParams.WRAP_CONTENT;
        p.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        return p;
    }

    // ============================ подключение ============================

    private boolean isSoundbar(BluetoothDevice d) {
        try {
            // по имени: MAC меняется при перепаривании (старый AC:…:B1:26 оказался наушниками)
            String n = d.getName();
            if (n != null) {
                String s = n.toLowerCase(java.util.Locale.US);
                if (s.contains("soundbar") || s.contains("q-series") || s.contains("q600")) return true;
            }
            return false;
        } catch (SecurityException e) {
            return false;
        }
    }

    private void setupDeviceSpinner() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        List<String> names = new ArrayList<>();
        final List<BluetoothDevice> devices = new ArrayList<>();
        try {
            if (adapter != null && adapter.isEnabled()) {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                for (BluetoothDevice d : bonded) {
                    if (d.getName() == null) continue;
                    names.add(d.getName());
                    devices.add(d);
                }
            }
        } catch (SecurityException e) {
            // разрешение ещё не выдано
        }
        // саундбар — наверх списка
        int q = -1;
        for (int i = 0; i < devices.size(); i++) {
            if (isSoundbar(devices.get(i))) { q = i; break; }
        }
        if (q > 0) {
            names.add(0, names.remove(q));
            devices.add(0, devices.remove(q));
        }
        if (names.isEmpty()) {
            names.add(adapter != null && adapter.isEnabled()
                    ? "Нет сопряжённых устройств — сопрягите Q600F"
                    : "Bluetooth выключен");
        }
        ArrayAdapter<String> ap = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ap.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        deviceSpinner.setAdapter(ap);
        // саундбар выбирается и подключается сам, руками выбирать не нужно
        for (int i = 0; i < devices.size(); i++) {
            if (isSoundbar(devices.get(i))) {
                deviceSpinner.setSelection(i, false);
                connectTo(devices.get(i));
                break;
            }
        }
        deviceSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // первый колбэк при layout пропускаем — автоконнект уже сделан явно
                if (firstSpinnerFire) { firstSpinnerFire = false; return; }
                if (position < devices.size()) connectTo(devices.get(position));
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void connect() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { toast("Bluetooth не поддерживается"); return; }
        if (!adapter.isEnabled()) {
            adapter.enable();
            toast("Включаю Bluetooth…");
            return;
        }
        int pos = deviceSpinner.getSelectedItemPosition();
        BluetoothDevice picked = null;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            List<BluetoothDevice> all = new ArrayList<>(bonded);
            int i = 0;
            for (BluetoothDevice d : all) {
                if (isSoundbar(d)) i++;
                if (i == pos + 1) { picked = d; break; }
            }
            if (picked == null && pos < all.size()) picked = all.get(pos);
        } catch (SecurityException e) {
            requestBtPermission();
            return;
        }
        if (picked == null) {
            toast("Сначала сопрягите саундбар в настройках Bluetooth");
            return;
        }
        connectTo(picked);
    }

    private void connectTo(BluetoothDevice device) {
        if (client != null) client.disconnect();
        statusDot.getBackground().setTint(PRIMARY);
        setChipStyle(statusText, SURFACE_HIGH, PRIMARY);
        statusText.setText("Подключение…");
        statusDetail.setText("Подключаюсь к " + device.getName() + "…");
        client = new SoundbarClient(device, new SoundbarClient.Callback() {
            @Override public void onStatus(String s) {
                runOnUiThread(() -> {
                    boolean ok = s.startsWith("Подключено");
                    boolean fail = s.startsWith("Ошибка");
                    statusDetail.setText(s);
                    if (ok) {
                        statusDot.getBackground().setTint(PRIMARY);
                        setChipStyle(statusText, PRIMARY_CONTAINER, ON_PRIMARY_CONTAINER);
                        statusText.setText("Подключено");
                    } else if (fail) {
                        statusDot.getBackground().setTint(ERROR);
                        setChipStyle(statusText, ERROR_CONTAINER, ERROR);
                        statusText.setText("Ошибка");
                    } else {
                        statusDot.getBackground().setTint(TEXT_FAINT);
                        setChipStyle(statusText, SURFACE_HIGH, TEXT_DIM);
                        statusText.setText(s);
                    }
                    log(s);
                });
            }
            @Override public void onState(byte[] data) {
                runOnUiThread(() -> applyState(data));
            }
            @Override public void onLog(String line) {
                runOnUiThread(() -> log(line));
            }
        });
        client.connect();
    }

    private void applyState(byte[] data) {
        if (data == null || data.length < 7) return;
        int mode = data[5] & 0xff;
        int wooferRaw = data[6] & 0xff;
        int level = wooferRaw <= 5 ? -12 : wooferRaw - 12;
        activeMode = mode;
        highlightModes();
        int pos = level == -12 ? 0 : level + 12;
        wooferBar.setProgress(pos);
        wooferValue.setText(wooferLabel(level));
        if (data.length >= 8 && (data[0] & 0xff) == 0x13) {
            boolean drcOn = (data[7] & 0xff) == 1;
            if (drcOn != drcSwitch.isChecked()) drcSwitch.setChecked(drcOn, false);
        }
        log("Состояние: режим=" + MODES[modeIndexOf(mode)] + ", сабвуфер=" + wooferLabel(level));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void log(String s) {
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                .format(new java.util.Date());
        final String line = stamp + " " + s;
        try (java.io.FileWriter fw = new java.io.FileWriter(
                new java.io.File(getExternalFilesDir(null), "spp.log"), true)) {
            fw.write(line + "\n");
        } catch (IOException ignored) {
            // нет доступа — лог только на экране
        }
        if (logText == null) return;
        runOnUiThread(() -> {
            String old = logText.getText().toString();
            String next = old + s + "\n";
            if (next.length() > 4000) next = next.substring(next.length() - 4000);
            logText.setText(next);
        });
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}