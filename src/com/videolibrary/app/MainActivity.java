package com.videolibrary.app;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.AlphaAnimation;
import android.view.animation.AnimationSet;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LayoutAnimationController;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.TranslateAnimation;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.Collator;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PERM = 1, REQ_TRASH = 2, REQ_WRITE = 3;

    // Tipos de pantalla
    static final int K_ALL = 0, K_FOLDER = 1, K_MOVIES = 2, K_SERIES = 3, K_SHOW = 4, K_SEASON = 5, K_ADDED = 6,
            K_WATCHED = 7, K_PLAYLISTS = 8, K_PLAYLIST = 9, K_UNINDEXED = 10, K_FILES = 11, K_UPNP = 12,
            K_UPNP_DIR = 13, K_SHORTCUTS = 14, K_SMB = 15, K_SMB_DIR = 16;

    private static final String SAMSUNG_PLAYER = "com.samsung.android.video";
    static final Set<String> VIDEO_EXT = new HashSet<>(Arrays.asList("mp4", "mkv", "avi", "mov", "webm",
            "3gp", "m4v", "ts", "m2ts", "mts", "wmv", "flv", "mpg", "mpeg", "ogv", "vob", "divx", "rmvb", "3g2"));

    static final class Screen {
        final int kind;
        String title, arg, arg2;
        int scroll;

        Screen(int kind) {
            this.kind = kind;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService net = Executors.newCachedThreadPool();

    private Prefs prefs;
    private Db db;
    private View root, header, titleRow, selRow, tabsBox, tabIndicator, chipsScroll, emptyBox, toolbar, scrim;
    private ScrollView drawer;
    private LinearLayout drawerList;
    private GridView grid;
    private ImageView loading, emptyIcon;
    private TextView title, subtitle, selCount, emptyText, emptyButton, tabVideos, tabFolders;
    private TextView chipDate, chipTitle, chipSize, chipOrder;
    private ImageButton btnNav, btnView, btnAction;
    private EditText search;
    private ThumbLoader thumbs;
    private ItemAdapter adapter;
    private ObjectAnimator loadingAnim;

    // Biblioteca
    private List<VideoItem> all = new ArrayList<>();      // biblioteca visible (sin carpetas protegidas)
    private List<VideoItem> allRaw = new ArrayList<>();   // biblioteca completa
    private volatile Set<String> hiddenUris = new HashSet<>();
    private Set<String> lockedBuckets = new HashSet<>();
    private boolean privateUnlocked, launchingPlayer;
    private Map<String, VideoItem> byUri = new HashMap<>();
    private Map<Long, NameParser.Info> infos = new HashMap<>();
    /** Vídeos de las bibliotecas del NAS, ya clasificados. */
    private List<NasLibrary.Media> nas = new ArrayList<>();
    private final Runnable nasListener = () -> reloadLibrary(false);
    private Map<String, Db.Progress> progress = new HashMap<>();
    private boolean libraryLoaded;
    private int cMovies, cSeries, cAll, cAdded, cUnindexed;

    // Estado de pantalla
    private final ArrayList<Screen> stack = new ArrayList<>();
    private List<Entry> base = new ArrayList<>();
    private final List<Entry> shown = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private int gen;
    private int allTab;
    private boolean gridMode;
    private int sortBy;
    private boolean asc;
    private String query = "";
    private Runnable pendingWrite;
    private boolean askedOnce, drawerOpen, toolbarShown;
    private int insetBottom, insetLeft, insetRight, insetTop;
    private List<Upnp.Server> servers;
    private String lastError;

    private final ContentObserver observer = new ContentObserver(main) {
        @Override
        public void onChange(boolean selfChange) {
            main.removeCallbacks(reloadRunnable);
            main.postDelayed(reloadRunnable, 600);
        }
    };
    private final Runnable reloadRunnable = () -> reloadLibrary(false);

    // ================================================================ ciclo de vida

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.activity_main);
        prefs = new Prefs(this);
        db = Db.get(this);
        gridMode = prefs.raw().getBoolean("grid", false);
        sortBy = prefs.raw().getInt("sortBy", 0);
        asc = prefs.raw().getBoolean("asc", false);
        allTab = prefs.raw().getInt("tab", 0);

        bindViews();
        thumbs = new ThumbLoader(this, () -> adapter.notifyDataSetChanged());
        adapter = new ItemAdapter();
        setupInsets();
        setupHeader();
        setupToolbar();
        setupGrid();

        Screen first = new Screen(prefs.raw().getInt("rootKind", K_ALL));
        if (first.kind == K_UPNP_DIR || first.kind > K_SMB || first.kind == K_FOLDER || first.kind == K_SHOW
                || first.kind == K_SEASON || first.kind == K_PLAYLIST) first = new Screen(K_ALL);
        stack.add(first);
        buildDrawer();
        applyLayoutMode();
        updateChips();
        tabsBox.post(() -> moveTabIndicator(false));
        render(true);

        if (hasMediaPermission()) reloadLibrary(true);
        else askPermission();
        if (savedInstanceState == null) Updater.autoCheck(this);
        NasLibrary.listeners.add(nasListener);
        if (savedInstanceState == null) NasLibrary.scanStale(this, false);
    }

    @Override
    protected void onDestroy() {
        NasLibrary.listeners.remove(nasListener);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        getContentResolver().registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer);
        if (hasMediaPermission()) reloadLibrary(false);
        int k = top().kind;
        if (k == K_FILES || k == K_WATCHED || k == K_PLAYLIST) render(false);
        Updater.resumePending(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(observer);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Al salir de la app las carpetas privadas se vuelven a bloquear (no al abrir el reproductor)
        if (privateUnlocked && !launchingPlayer && !isChangingConfigurations()) {
            privateUnlocked = false;
            int k = top().kind;
            if (k == K_FOLDER && lockedBuckets.contains(top().arg)) onBackPressed();
            refreshLock();
        }
        launchingPlayer = false;
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_MODERATE) thumbs.clearMemory();
    }

    @Override
    public void onBackPressed() {
        if (drawerOpen) closeDrawer();
        else if (!selected.isEmpty()) exitSelection();
        else if (!query.isEmpty()) clearSearch();
        else if (stack.size() > 1) pop();
        else super.onBackPressed();
    }

    // ================================================================ vistas

    private void bindViews() {
        root = findViewById(R.id.root);
        header = findViewById(R.id.header);
        titleRow = findViewById(R.id.title_row);
        selRow = findViewById(R.id.sel_row);
        tabsBox = findViewById(R.id.tabs);
        tabIndicator = findViewById(R.id.tab_indicator);
        chipsScroll = findViewById(R.id.chips_scroll);
        emptyBox = findViewById(R.id.empty);
        emptyIcon = findViewById(R.id.empty_icon);
        emptyText = findViewById(R.id.empty_text);
        emptyButton = findViewById(R.id.empty_button);
        toolbar = findViewById(R.id.toolbar);
        scrim = findViewById(R.id.scrim);
        drawer = findViewById(R.id.drawer);
        drawerList = findViewById(R.id.drawer_list);
        grid = findViewById(R.id.grid);
        loading = findViewById(R.id.loading);
        title = findViewById(R.id.title);
        subtitle = findViewById(R.id.subtitle);
        selCount = findViewById(R.id.sel_count);
        tabVideos = findViewById(R.id.tab_videos);
        tabFolders = findViewById(R.id.tab_folders);
        chipDate = findViewById(R.id.chip_date);
        chipTitle = findViewById(R.id.chip_title);
        chipSize = findViewById(R.id.chip_size);
        chipOrder = findViewById(R.id.chip_order);
        btnNav = findViewById(R.id.btn_nav);
        btnView = findViewById(R.id.btn_view);
        btnAction = findViewById(R.id.btn_action);
        search = findViewById(R.id.search);
    }

    private void setupInsets() {
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            Insets b = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            insetBottom = b.bottom;
            insetLeft = b.left;
            insetRight = b.right;
            insetTop = b.top;
            int left = wide ? 0 : b.left;
            header.setPadding(dp(wide ? 24 : 16) + left, b.top + dp(8), dp(wide ? 20 : 12) + b.right, dp(8));
            applyGridPadding();
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) toolbar.getLayoutParams();
            lp.bottomMargin = b.bottom + dp(20);
            toolbar.setLayoutParams(lp);
            drawerList.setPadding(dp(12) + b.left, b.top + dp(12), dp(12), b.bottom + dp(16));
            return WindowInsets.CONSUMED;
        });
    }

    private void applyGridPadding() {
        int extra = selected.isEmpty() ? dp(24) : dp(112);
        int side = wide ? dp(20) : dp(12);
        grid.setPadding(side + (wide ? 0 : insetLeft), dp(4), side + insetRight, insetBottom + extra);
    }

    private void setupHeader() {
        btnNav.setOnClickListener(v -> {
            if (stack.size() > 1) pop();
            else openDrawer();
        });
        btnView.setOnClickListener(v -> {
            gridMode = !gridMode;
            prefs.put("grid", gridMode);
            configureGrid();
            grid.setAdapter(adapter);
            applyFilter(true);
        });
        btnAction.setOnClickListener(v -> onHeaderAction());
        findViewById(R.id.btn_close).setOnClickListener(v -> exitSelection());
        findViewById(R.id.btn_select_all).setOnClickListener(v -> {
            boolean allSel = true;
            for (Entry e : shown) if (e.isPlayable() && !selected.contains(e.key)) allSel = false;
            if (allSel) exitSelection();
            else {
                for (Entry e : shown) if (e.isPlayable()) selected.add(e.key);
                updateSelectionUi();
            }
        });
        tabVideos.setOnClickListener(v -> selectTab(0));
        tabFolders.setOnClickListener(v -> selectTab(1));
        tabsBox.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) moveTabIndicator(false);
        });
        chipDate.setOnClickListener(v -> setSort(0));
        chipTitle.setOnClickListener(v -> setSort(1));
        chipSize.setOnClickListener(v -> setSort(2));
        chipOrder.setOnClickListener(v -> {
            asc = !asc;
            prefs.put("asc", asc);
            updateChips();
            applyFilter(true);
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!query.equals(s.toString())) {
                    query = s.toString();
                    applyFilter(false);
                }
            }
        });
        search.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard();
                return true;
            }
            return false;
        });
        scrim.setOnClickListener(v -> closeDrawer());
    }

    private void setupGrid() {
        configureGrid();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> onItemClick(pos));
        grid.setOnItemLongClickListener((p, v, pos, id) -> onItemLongClick(pos));
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL) hideKeyboard();
            }

            @Override
            public void onScroll(AbsListView v, int first, int visible, int total) {
            }
        });
    }

    // ================================================================ tablets

    /** Tablet en horizontal (≥ 840 dp): menú lateral fijo a la izquierda, como en apps de escritorio. */
    private boolean wide;
    private static final int WIDE_DRAWER_DP = 300;

    private boolean isTablet() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    private void applyLayoutMode() {
        boolean w = getResources().getConfiguration().screenWidthDp >= 840;
        wide = w;
        View content = ((ViewGroup) root).getChildAt(0);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) content.getLayoutParams();
        lp.setMarginStart(w ? dp(WIDE_DRAWER_DP) : 0);
        content.setLayoutParams(lp);
        FrameLayout.LayoutParams tl = (FrameLayout.LayoutParams) toolbar.getLayoutParams();
        tl.setMarginStart(w ? dp(WIDE_DRAWER_DP) : 0);
        toolbar.setLayoutParams(tl);
        drawer.animate().cancel();
        scrim.animate().cancel();
        if (w) {
            ViewGroup.LayoutParams dl = drawer.getLayoutParams();
            dl.width = dp(WIDE_DRAWER_DP);
            drawer.setLayoutParams(dl);
            drawerOpen = false;
            drawer.setVisibility(View.VISIBLE);
            drawer.setTranslationX(0);
            drawer.setElevation(0);
            drawer.setBackgroundColor(getColor(R.color.surface_container));
            scrim.setVisibility(View.GONE);
            scrim.setAlpha(0f);
        } else {
            drawer.setElevation(dp(2));
            drawer.setBackgroundResource(R.drawable.bg_drawer);
            if (!drawerOpen) {
                drawer.setVisibility(View.GONE);
                scrim.setVisibility(View.GONE);
            }
        }
        root.requestApplyInsets();
        updateChrome();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyLayoutMode();
        int first = grid.getFirstVisiblePosition();
        configureGrid();
        adapter.notifyDataSetChanged();
        grid.setSelection(first);
        tabsBox.post(() -> moveTabIndicator(false));
    }

    private void configureGrid() {
        grid.setNumColumns(GridView.AUTO_FIT);
        // En móvil: lista de 1 columna y cuadrícula de 2. En tablet: lista de 2 columnas y tarjetas más grandes.
        grid.setColumnWidth(dp(gridMode ? (isTablet() ? 200 : 168) : 360));
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(gridMode ? 10 : 8));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        AnimationSet set = new AnimationSet(true);
        set.addAnimation(new AlphaAnimation(0f, 1f));
        set.addAnimation(new TranslateAnimation(0, 0, dp(28), 0));
        set.setDuration(320);
        set.setInterpolator(new DecelerateInterpolator(2f));
        grid.setLayoutAnimation(new LayoutAnimationController(set, 0.05f));
    }

    // ================================================================ menú lateral

    private void buildDrawer() {
        drawerList.removeAllViews();
        TextView h = new TextView(this);
        h.setText("Vídeo");
        h.setTextSize(30);
        h.setTypeface(Typeface.create(Typeface.SANS_SERIF, 800, false));
        h.setTextColor(getColor(R.color.on_surface));
        h.setPadding(dp(16), dp(12), dp(16), dp(8));
        drawerList.addView(h);

        section("Biblioteca");
        navItem(K_MOVIES, R.drawable.ic_movie, "Películas", cMovies);
        navItem(K_SERIES, R.drawable.ic_tv, "Series", cSeries);
        navItem(K_ALL, R.drawable.ic_film, "Todos los vídeos", cAll);
        navItem(K_ADDED, R.drawable.ic_new, "Recién añadido", cAdded);
        navItem(K_WATCHED, R.drawable.ic_history, "Recién visto", -1);
        navItem(K_PLAYLISTS, R.drawable.ic_playlist, "Listas de reproducción", -1);
        navItem(K_UNINDEXED, R.drawable.ic_unindexed, "Vídeos no indexados", cUnindexed);

        section("Red y archivos");
        navItem(K_FILES, R.drawable.ic_storage, "Almacenamiento", -1);
        navItem(K_SMB, R.drawable.ic_lan, "Red local (SMB)", -1);
        navItem(K_UPNP, R.drawable.ic_dns, "Servidores (UPnP/DLNA)", -1);
        navItem(K_SHORTCUTS, R.drawable.ic_link, "Accesos directos de red", -1);

        section("App");
        actionItem(R.drawable.ic_settings, "Ajustes", null, () ->
                startActivity(new Intent(this, SettingsActivity.class)));
        actionItem(R.drawable.ic_refresh, "Re-escanear", null, this::rescan);
        actionItem(R.drawable.ic_help, "Ayuda", null, this::showHelp);
    }

    private void section(String name) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(14);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
        t.setTextColor(getColor(R.color.primary));
        t.setPadding(dp(16), dp(20), dp(16), dp(8));
        drawerList.addView(t);
    }

    private LinearLayout drawerRow(int icon, String label, String badge, boolean active) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), 0, dp(20), 0);
        r.setBackgroundResource(active ? R.drawable.bg_drawer_active : R.drawable.bg_pill_btn);
        int fg = getColor(active ? R.color.on_secondary_container : R.color.on_surface_variant);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(fg));
        r.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setTextColor(getColor(active ? R.color.on_secondary_container : R.color.on_surface));
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, active ? 700 : 500, false));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = dp(14);
        lp.rightMargin = dp(8);
        r.addView(t, lp);
        if (badge != null) {
            TextView b = new TextView(this);
            b.setText(badge);
            b.setTextSize(13);
            b.setTextColor(fg);
            b.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
            r.addView(b);
        }
        r.setStateListAnimator(android.animation.AnimatorInflater.loadStateListAnimator(this, R.animator.press_scale));
        drawerList.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        return r;
    }

    private void navItem(final int kind, int icon, String label, int count) {
        boolean active = stack.get(0).kind == kind;
        LinearLayout r = drawerRow(icon, label, count >= 0 && libraryLoaded ? String.valueOf(count) : null, active);
        r.setOnClickListener(v -> {
            closeDrawer();
            exitSelection();
            Screen s = new Screen(kind);
            stack.clear();
            stack.add(s);
            prefs.put("rootKind", kind);
            clearSearchSilently();
            updateChips();
            buildDrawer();
            render(true);
        });
    }

    private void actionItem(int icon, String label, String badge, final Runnable action) {
        LinearLayout r = drawerRow(icon, label, badge, false);
        r.setOnClickListener(v -> {
            closeDrawer();
            main.postDelayed(action, 200);
        });
    }

    private void openDrawer() {
        if (wide) return;
        hideKeyboard();
        drawerOpen = true;
        int w = Math.min(dp(340), Math.round(root.getWidth() * 0.86f));
        ViewGroup.LayoutParams lp = drawer.getLayoutParams();
        lp.width = w;
        drawer.setLayoutParams(lp);
        drawer.setVisibility(View.VISIBLE);
        scrim.setVisibility(View.VISIBLE);
        drawer.setTranslationX(-w);
        drawer.animate().translationX(0).setDuration(380).setInterpolator(new OvershootInterpolator(0.6f)).start();
        scrim.animate().alpha(1f).setDuration(250).start();
    }

    private void closeDrawer() {
        if (wide || !drawerOpen) return;
        drawerOpen = false;
        drawer.animate().translationX(-drawer.getWidth()).setDuration(220)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (!drawerOpen) drawer.setVisibility(View.GONE);
                }).start();
        scrim.animate().alpha(0f).setDuration(220).withEndAction(() -> {
            if (!drawerOpen) scrim.setVisibility(View.GONE);
        }).start();
    }

    // ================================================================ navegación

    private Screen top() {
        return stack.get(stack.size() - 1);
    }

    private void push(Screen s) {
        exitSelection();
        top().scroll = grid.getFirstVisiblePosition();
        stack.add(s);
        clearSearchSilently();
        updateChips();
        render(true);
        grid.setSelection(0);
    }

    private void pop() {
        exitSelection();
        stack.remove(stack.size() - 1);
        clearSearchSilently();
        updateChips();
        final int pos = top().scroll;
        render(true);
        grid.post(() -> grid.setSelection(pos));
    }

    private boolean isSortable(int kind) {
        return kind == K_ALL || kind == K_FOLDER || kind == K_MOVIES || kind == K_SERIES || kind == K_UNINDEXED
                || kind == K_FILES || kind == K_SMB_DIR;
    }

    private boolean isAsync(int kind) {
        return kind == K_WATCHED || kind == K_PLAYLISTS || kind == K_PLAYLIST || kind == K_FILES || kind == K_UPNP
                || kind == K_UPNP_DIR || kind == K_SHORTCUTS || kind == K_SMB || kind == K_SMB_DIR;
    }

    private boolean dependsOnLibrary(int kind) {
        return !(kind == K_FILES || kind == K_UPNP || kind == K_UPNP_DIR || kind == K_SHORTCUTS || kind == K_SMB
                || kind == K_SMB_DIR);
    }

    /** Construye las entradas de la pantalla actual (síncronas o en segundo plano). */
    private void render(boolean animate) {
        final int g = ++gen;
        final Screen s = top();
        lastError = null;
        if (isAsync(s.kind)) {
            if (base.isEmpty() || animate) {
                base = new ArrayList<>();
                applyFilter(false);
                showLoading(true);
            }
            final Map<String, VideoItem> lib = byUri;
            net.execute(() -> {
                List<Entry> list;
                Exception error = null;
                try {
                    list = buildAsync(s, lib);
                } catch (Exception e) {
                    list = new ArrayList<>();
                    error = e;
                }
                final List<Entry> result = list;
                final Exception err = error;
                main.post(() -> {
                    if (g != gen) return;
                    showLoading(false);
                    base = result;
                    applyFilter(animate);
                    if (err instanceof Smb.AuthRequired && s.arg != null) {
                        // El equipo pide usuario y contraseña: se piden y se reintenta
                        editSmbServer(null, Smb.hostOf(s.arg), true, srv -> render(true));
                    } else if (err != null) {
                        lastError = friendlyError(err);
                        updateEmpty();
                    }
                });
            });
        } else {
            showLoading(false);
            base = buildSync(s);
            applyFilter(animate);
        }
    }

    // ================================================================ biblioteca (MediaStore)

    private void reloadLibrary(final boolean animate) {
        if (!hasMediaPermission()) return;
        final ContentResolver cr = getContentResolver();
        io.execute(() -> {
            final List<VideoItem> list = queryVideos(cr);
            final Map<String, VideoItem> map = new HashMap<>();
            final Map<Long, NameParser.Info> inf = new HashMap<>();
            for (VideoItem v : list) {
                map.put(v.uriString, v);
                inf.put(v.id, NameParser.parse(v.name, v.durationMs, v.relPath));
            }
            final Map<String, Db.Progress> prog = db.allProgress();
            final List<NasLibrary.Media> nm = NasLibrary.load(this);
            main.post(() -> {
                allRaw = list;
                nas = nm;
                applyLock();
                byUri = map;
                infos = inf;
                progress = prog;
                libraryLoaded = true;
                computeCounts();
                buildDrawer();
                Set<String> alive = new HashSet<>(map.keySet());
                if (!dependsOnLibrary(top().kind)) {
                    adapter.notifyDataSetChanged();
                } else {
                    render(animate);
                }
                selected.retainAll(alive);
                updateSelectionUi();
            });
        });
    }

    /** Oculta los vídeos de carpetas protegidas (salvo que se hayan desbloqueado en esta sesión). */
    private void applyLock() {
        lockedBuckets = prefs.lockedFolders();
        if (lockedBuckets.isEmpty() || privateUnlocked) {
            all = allRaw;
            hiddenUris = new HashSet<>();
            return;
        }
        List<VideoItem> vis = new ArrayList<>();
        Set<String> hid = new HashSet<>();
        for (VideoItem v : allRaw) {
            if (lockedBuckets.contains(v.bucketId)) hid.add(v.uriString);
            else vis.add(v);
        }
        all = vis;
        hiddenUris = hid;
    }

    private void refreshLock() {
        applyLock();
        computeCounts();
        buildDrawer();
        render(false);
    }

    /** Pide huella, cara o el PIN del dispositivo. */
    private void authenticate(String title, Runnable onOk) {
        try {
            android.hardware.biometrics.BiometricPrompt bp = new android.hardware.biometrics.BiometricPrompt.Builder(this)
                    .setTitle(title)
                    .setSubtitle("Carpetas privadas")
                    .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build();
            bp.authenticate(new android.os.CancellationSignal(), getMainExecutor(),
                    new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult r) {
                            onOk.run();
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence msg) {
                            if (code != android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                                    && code != android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_CANCELED)
                                toast(String.valueOf(msg));
                        }
                    });
        } catch (Exception e) {
            toast("Configura una huella o un bloqueo de pantalla para proteger carpetas");
        }
    }

    private static List<VideoItem> queryVideos(ContentResolver cr) {
        List<VideoItem> list = new ArrayList<>();
        String[] proj = {"_id", "_display_name", "duration", "_size", "date_modified", "datetaken", "date_added",
                "bucket_id", "bucket_display_name", "relative_path", "width", "height", "mime_type"};
        try (Cursor c = cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, null, null, null)) {
            if (c == null) return list;
            while (c.moveToNext()) {
                long taken = c.getLong(5);
                long date = taken > 0 ? taken : c.getLong(4) * 1000L;
                list.add(new VideoItem(c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3), date,
                        c.getLong(6) * 1000L, c.getString(7), c.getString(8), c.getString(9), c.getInt(10),
                        c.getInt(11), c.getString(12)));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private void computeCounts() {
        cAll = all.size();
        cMovies = 0;
        cUnindexed = 0;
        cAdded = 0;
        Set<String> shows = new HashSet<>();
        long since = System.currentTimeMillis() - prefs.recentDays() * DateUtils.DAY_IN_MILLIS;
        for (VideoItem v : all) {
            NameParser.Info i = infos.get(v.id);
            if (i == null || i.kind == NameParser.UNINDEXED) cUnindexed++;
            else if (i.kind == NameParser.MOVIE) cMovies++;
            else shows.add(i.title.toLowerCase(Locale.ROOT));
            if (v.addedMs >= since) cAdded++;
        }
        for (NasLibrary.Media m : nas) {
            if (m.info.kind == NameParser.MOVIE) cMovies++;
            else if (m.info.kind == NameParser.EPISODE) shows.add(m.info.title.toLowerCase(Locale.ROOT));
        }
        cSeries = shows.size();
    }

    /** Entrada de un vídeo del NAS (se reproduce por SMB, como los de Red local). */
    private Entry nasEntry(NasLibrary.Media m) {
        Entry e = new Entry(Entry.SMB_FILE, m.item.name, m.item.url);
        e.icon = R.drawable.ic_lan;
        e.thumbPath = m.item.url;
        e.size = m.item.size;
        e.date = m.item.date;
        e.dim = m.offline;
        return e;
    }

    private String nasSubtitle(NasLibrary.Media m) {
        return m.item.name + "\n" + (m.offline ? "NAS sin conexión" : Formatter.formatShortFileSize(this, m.item.size))
                + "  ·  " + m.libName;
    }

    // ================================================================ construcción de entradas

    private Entry videoEntry(VideoItem v, boolean showFolder) {
        Entry e = Entry.of(v);
        String sub = Formatter.formatShortFileSize(this, v.size) + "  ·  " + dateFmt(v.dateMs);
        if (showFolder && !v.bucketName.isEmpty()) sub += "\n" + v.bucketName;
        e.subtitle = sub;
        return e;
    }

    private List<Entry> buildSync(Screen s) {
        List<Entry> out = new ArrayList<>();
        switch (s.kind) {
            case K_ALL:
                if (allTab == 0) {
                    for (VideoItem v : all) out.add(videoEntry(v, true));
                } else {
                    Map<String, Entry> map = new LinkedHashMap<>();
                    for (VideoItem v : allRaw) {
                        boolean locked = lockedBuckets.contains(v.bucketId);
                        Entry f = map.get(v.bucketId);
                        if (f == null) {
                            f = new Entry(Entry.FOLDER, v.bucketName.isEmpty() ? "(sin nombre)" : v.bucketName, v.bucketId);
                            f.icon = locked ? R.drawable.ic_lock : R.drawable.ic_folder;
                            f.extra = v.relPath;
                            map.put(v.bucketId, f);
                        }
                        f.count++;
                        f.size = f.count;
                        if (v.dateMs >= f.date) {
                            f.date = v.dateMs;
                            // La miniatura de una carpeta protegida no se enseña hasta desbloquearla
                            if (!locked || privateUnlocked) f.thumbId = v.id;
                        }
                    }
                    for (Entry f : map.values()) {
                        boolean locked = lockedBuckets.contains(f.key);
                        f.subtitle = locked && !privateUnlocked ? "Protegida con huella"
                                : plural(f.count, "vídeo", "vídeos") + (locked ? "  ·  protegida" : "");
                    }
                    out.addAll(map.values());
                }
                break;
            case K_FOLDER:
                for (VideoItem v : all) if (v.bucketId.equals(s.arg)) out.add(videoEntry(v, false));
                if (out.isEmpty() && privateUnlocked)
                    for (VideoItem v : allRaw) if (v.bucketId.equals(s.arg)) out.add(videoEntry(v, false));
                break;
            case K_MOVIES:
                for (VideoItem v : all) {
                    NameParser.Info i = infos.get(v.id);
                    if (i == null || i.kind != NameParser.MOVIE) continue;
                    Entry e = videoEntry(v, false);
                    e.title = i.title + (i.year > 0 ? " (" + i.year + ")" : "");
                    e.subtitle = v.name + "\n" + Formatter.formatShortFileSize(this, v.size);
                    e.posterUrl = poster(i.title, i.year, false);
                    out.add(e);
                }
                for (NasLibrary.Media m : nas) {
                    NameParser.Info i = m.info;
                    if (i.kind != NameParser.MOVIE) continue;
                    Entry e = nasEntry(m);
                    e.title = i.title + (i.year > 0 ? " (" + i.year + ")" : "");
                    e.subtitle = nasSubtitle(m);
                    e.posterUrl = poster(i.title, i.year, false);
                    out.add(e);
                }
                break;
            case K_SERIES: {
                Map<String, Entry> shows = new LinkedHashMap<>();
                Map<String, Set<Integer>> seasons = new HashMap<>();
                Map<String, int[]> firstEp = new HashMap<>();
                for (VideoItem v : all) {
                    NameParser.Info i = infos.get(v.id);
                    if (i == null || i.kind != NameParser.EPISODE) continue;
                    String key = i.title.toLowerCase(Locale.ROOT);
                    Entry sh = shows.get(key);
                    if (sh == null) {
                        sh = new Entry(Entry.SHOW, i.title, key);
                        sh.icon = R.drawable.ic_tv;
                        shows.put(key, sh);
                        seasons.put(key, new TreeSet<>());
                        firstEp.put(key, new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE});
                    }
                    sh.count++;
                    sh.size = sh.count;
                    sh.date = Math.max(sh.date, v.dateMs);
                    seasons.get(key).add(i.season);
                    int[] fe = firstEp.get(key);
                    if (i.season < fe[0] || (i.season == fe[0] && i.episode < fe[1])) {
                        fe[0] = i.season;
                        fe[1] = i.episode;
                        sh.thumbId = v.id;
                    }
                }
                for (NasLibrary.Media m : nas) {
                    NameParser.Info i = m.info;
                    if (i.kind != NameParser.EPISODE) continue;
                    String key = i.title.toLowerCase(Locale.ROOT);
                    Entry sh = shows.get(key);
                    if (sh == null) {
                        sh = new Entry(Entry.SHOW, i.title, key);
                        sh.icon = R.drawable.ic_tv;
                        shows.put(key, sh);
                        seasons.put(key, new TreeSet<>());
                        firstEp.put(key, new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE});
                        sh.dim = true;
                    }
                    if (!m.offline) sh.dim = false;
                    sh.count++;
                    sh.size = sh.count;
                    sh.date = Math.max(sh.date, m.item.date);
                    seasons.get(key).add(i.season);
                    int[] fe = firstEp.get(key);
                    if (sh.thumbId < 0 && (i.season < fe[0] || (i.season == fe[0] && i.episode < fe[1]))) {
                        fe[0] = i.season;
                        fe[1] = i.episode;
                        sh.thumbPath = m.item.url;
                    }
                }
                for (Map.Entry<String, Entry> me : shows.entrySet()) {
                    Entry sh = me.getValue();
                    int ns = seasons.get(me.getKey()).size();
                    sh.extra = String.valueOf(ns);
                    sh.subtitle = plural(sh.count, "episodio", "episodios") + "  ·  "
                            + plural(ns, "temporada", "temporadas");
                    sh.posterUrl = poster(sh.title, 0, true);
                    out.add(sh);
                }
                break;
            }
            case K_SHOW: {
                TreeMap<Integer, Entry> map = new TreeMap<>();
                for (VideoItem v : all) {
                    NameParser.Info i = infos.get(v.id);
                    if (i == null || i.kind != NameParser.EPISODE || !i.title.toLowerCase(Locale.ROOT).equals(s.arg))
                        continue;
                    Entry se = map.get(i.season);
                    if (se == null) {
                        se = new Entry(Entry.SEASON, i.season > 0 ? "Temporada " + i.season : "Especiales",
                                String.valueOf(i.season));
                        se.icon = R.drawable.ic_tv;
                        se.date = Integer.MAX_VALUE;
                        map.put(i.season, se);
                    }
                    se.count++;
                    if (i.episode < se.date) {
                        se.date = i.episode;
                        se.thumbId = v.id;
                    }
                }
                for (NasLibrary.Media m : nas) {
                    NameParser.Info i = m.info;
                    if (i.kind != NameParser.EPISODE || !i.title.toLowerCase(Locale.ROOT).equals(s.arg)) continue;
                    Entry se = map.get(i.season);
                    if (se == null) {
                        se = new Entry(Entry.SEASON, i.season > 0 ? "Temporada " + i.season : "Especiales",
                                String.valueOf(i.season));
                        se.icon = R.drawable.ic_tv;
                        se.date = Integer.MAX_VALUE;
                        se.dim = true;
                        map.put(i.season, se);
                    }
                    if (!m.offline) se.dim = false;
                    se.count++;
                    if (se.thumbId < 0 && i.episode < se.date) {
                        se.date = i.episode;
                        se.thumbPath = m.item.url;
                    }
                }
                for (Entry se : map.values()) {
                    se.subtitle = plural(se.count, "episodio", "episodios");
                    out.add(se);
                }
                break;
            }
            case K_SEASON: {
                List<Object[]> eps = new ArrayList<>();
                for (VideoItem v : all) {
                    NameParser.Info i = infos.get(v.id);
                    if (i == null || i.kind != NameParser.EPISODE || !i.title.toLowerCase(Locale.ROOT).equals(s.arg))
                        continue;
                    if (s.arg2 != null && !String.valueOf(i.season).equals(s.arg2)) continue;
                    eps.add(new Object[]{i, v});
                }
                for (NasLibrary.Media m : nas) {
                    NameParser.Info i = m.info;
                    if (i.kind != NameParser.EPISODE || !i.title.toLowerCase(Locale.ROOT).equals(s.arg)) continue;
                    if (s.arg2 != null && !String.valueOf(i.season).equals(s.arg2)) continue;
                    eps.add(new Object[]{i, m});
                }
                Collections.sort(eps, (a, b) -> {
                    NameParser.Info x = (NameParser.Info) a[0], y = (NameParser.Info) b[0];
                    return x.season != y.season ? Integer.compare(x.season, y.season) : Integer.compare(x.episode, y.episode);
                });
                for (Object[] o : eps) {
                    NameParser.Info i = (NameParser.Info) o[0];
                    Entry e;
                    if (o[1] instanceof VideoItem) {
                        VideoItem v = (VideoItem) o[1];
                        e = videoEntry(v, false);
                        e.subtitle = v.name + "\n" + Formatter.formatShortFileSize(this, v.size);
                    } else {
                        NasLibrary.Media m = (NasLibrary.Media) o[1];
                        e = nasEntry(m);
                        e.subtitle = nasSubtitle(m);
                    }
                    e.title = (s.arg2 == null ? "T" + i.season + " · " : "") + "Episodio " + i.episode;
                    out.add(e);
                }
                break;
            }
            case K_ADDED: {
                long since = System.currentTimeMillis() - prefs.recentDays() * DateUtils.DAY_IN_MILLIS;
                List<VideoItem> list = new ArrayList<>();
                for (VideoItem v : all) if (v.addedMs >= since) list.add(v);
                Collections.sort(list, (a, b) -> Long.compare(b.addedMs, a.addedMs));
                for (VideoItem v : list) {
                    Entry e = videoEntry(v, false);
                    e.subtitle = "Añadido " + DateUtils.getRelativeTimeSpanString(v.addedMs, System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS) + "\n" + (v.bucketName.isEmpty() ? "" : v.bucketName + "  ·  ")
                            + Formatter.formatShortFileSize(this, v.size);
                    out.add(e);
                }
                break;
            }
            case K_UNINDEXED:
                for (VideoItem v : all) {
                    NameParser.Info i = infos.get(v.id);
                    if (i == null || i.kind == NameParser.UNINDEXED) out.add(videoEntry(v, true));
                }
                break;
        }
        return out;
    }

    private boolean tmdbScheduled;

    /** Póster de TMDb si ya se conoce; si no, lo busca en segundo plano (solo con clave del usuario). */
    private String poster(final String title, final int year, final boolean tv) {
        final String key = prefs.tmdbKey();
        if (!prefs.posters() || key.isEmpty() || title == null || title.isEmpty()) return null;
        Tmdb.Info inf = Tmdb.cached(this, title, year, tv);
        if (inf != null) return inf.poster;
        if (!Tmdb.known(this, title, year, tv)) {
            net.execute(() -> {
                if (Tmdb.lookup(this, key, title, year, tv)) {
                    main.post(() -> {
                        if (tmdbScheduled) return;
                        tmdbScheduled = true;
                        main.postDelayed(() -> {
                            tmdbScheduled = false;
                            int k = top().kind;
                            if (k == K_MOVIES || k == K_SERIES) render(false);
                        }, 700);
                    });
                }
            });
        }
        return null;
    }

    private Entry entryForUri(String uri, String title, String extra, Map<String, VideoItem> lib) {
        VideoItem v = lib.get(uri);
        if (v != null) return videoEntry(v, false);
        if (uri.startsWith("file:")) {
            String path = Uri.parse(uri).getPath();
            Entry e = new Entry(Entry.FILE, title != null ? title : new File(path).getName(), path);
            e.thumbPath = path;
            e.icon = R.drawable.ic_film;
            return e;
        }
        if (uri.startsWith("smb://")) {
            Entry e = new Entry(Entry.SMB_FILE, title != null ? title : uri.substring(uri.lastIndexOf('/') + 1), uri);
            e.thumbPath = uri;
            e.icon = R.drawable.ic_lan;
            return e;
        }
        Entry e = new Entry(Entry.NET_VIDEO, title != null ? title : uri, uri);
        e.thumbUrl = extra != null && extra.startsWith("http") ? extra : null;
        e.icon = R.drawable.ic_dns;
        return e;
    }

    private List<Entry> buildAsync(Screen s, Map<String, VideoItem> lib) throws Exception {
        List<Entry> out = new ArrayList<>();
        switch (s.kind) {
            case K_WATCHED: {
                long now = System.currentTimeMillis();
                Set<String> hid = hiddenUris;
                for (Db.Progress p : db.recentlyWatched(300)) {
                    if (hid.contains(p.uri)) continue;
                    Entry e = entryForUri(p.uri, p.title, p.extra, lib);
                    String state = p.watched ? "Visto" : (p.duration > 0 && p.position > 0
                            ? "Quedan " + PlayerActivity.fmt(p.duration - p.position) : "Empezado");
                    e.subtitle = state + "  ·  " + DateUtils.getRelativeTimeSpanString(p.lastPlayed, now,
                            DateUtils.MINUTE_IN_MILLIS);
                    out.add(e);
                }
                break;
            }
            case K_PLAYLISTS: {
                Entry add = new Entry(Entry.ACTION, "Nueva lista", "new");
                add.icon = R.drawable.ic_add;
                add.subtitle = "Crea una lista de reproducción";
                out.add(add);
                for (Db.Playlist p : db.playlists()) {
                    Entry e = new Entry(Entry.PLAYLIST, p.name, String.valueOf(p.id));
                    e.icon = R.drawable.ic_playlist;
                    e.count = p.count;
                    e.subtitle = plural(p.count, "vídeo", "vídeos");
                    if (p.firstUri != null) {
                        VideoItem v = lib.get(p.firstUri);
                        if (v != null) e.thumbId = v.id;
                    }
                    out.add(e);
                }
                break;
            }
            case K_PLAYLIST:
                for (Db.PlaylistItem it : db.playlistItems(Long.parseLong(s.arg))) {
                    if (hiddenUris.contains(it.uri)) continue;
                    out.add(entryForUri(it.uri, it.title, it.extra, lib));
                }
                break;
            case K_SHORTCUTS:
                for (Db.Shortcut sc : db.shortcuts()) {
                    Entry e = new Entry(Entry.SHORTCUT, sc.name, String.valueOf(sc.id));
                    e.icon = "file".equals(sc.kind) ? R.drawable.ic_storage
                            : "smb".equals(sc.kind) ? R.drawable.ic_lan : R.drawable.ic_dns;
                    e.extra = sc.kind;
                    e.extra2 = sc.location;
                    e.obj = sc;
                    e.subtitle = "file".equals(sc.kind) ? sc.location
                            : "smb".equals(sc.kind) ? "SMB  ·  " + sc.location.substring(6)
                            : "UPnP  ·  " + host(sc.location);
                    out.add(e);
                }
                break;
            case K_FILES:
                if (!Environment.isExternalStorageManager()) break;
                if (s.arg == null) {
                    StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
                    for (StorageVolume v : sm.getStorageVolumes()) {
                        File dir = v.getDirectory();
                        if (dir == null || !Environment.MEDIA_MOUNTED.equals(v.getState())) continue;
                        Entry e = new Entry(Entry.STORAGE, v.getDescription(this), dir.getAbsolutePath());
                        e.icon = v.isRemovable() ? R.drawable.ic_sd : R.drawable.ic_phone;
                        long free = dir.getFreeSpace(), total = dir.getTotalSpace();
                        e.subtitle = Formatter.formatShortFileSize(this, free) + " libres de "
                                + Formatter.formatShortFileSize(this, total);
                        out.add(e);
                    }
                } else {
                    File[] files = new File(s.arg).listFiles();
                    if (files == null) break;
                    boolean hidden = prefs.showHidden();
                    for (File f : files) {
                        if (!hidden && f.getName().startsWith(".")) continue;
                        if (f.isDirectory()) {
                            Entry e = new Entry(Entry.DIR, f.getName(), f.getAbsolutePath());
                            e.icon = R.drawable.ic_folder;
                            e.date = f.lastModified();
                            e.subtitle = dateFmt(e.date);
                            out.add(e);
                        } else {
                            String n = f.getName();
                            int dot = n.lastIndexOf('.');
                            String ext = dot > 0 ? n.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
                            if (!VIDEO_EXT.contains(ext)) continue;
                            Entry e = new Entry(Entry.FILE, n, f.getAbsolutePath());
                            e.icon = R.drawable.ic_film;
                            e.thumbPath = f.getAbsolutePath();
                            e.date = f.lastModified();
                            e.size = f.length();
                            e.subtitle = Formatter.formatShortFileSize(this, e.size) + "  ·  " + dateFmt(e.date);
                            out.add(e);
                        }
                    }
                }
                break;
            case K_UPNP: {
                List<Upnp.Server> list = Upnp.discover(this, 4000);
                servers = list;
                Set<String> seenCtl = new HashSet<>();
                for (Upnp.Server sv : list) {
                    seenCtl.add(sv.controlUrl);
                    Entry e = new Entry(Entry.SERVER, sv.name, sv.controlUrl);
                    e.icon = R.drawable.ic_dns;
                    e.thumbUrl = sv.iconUrl;
                    e.subtitle = (sv.model != null ? sv.model + "  ·  " : "") + host(sv.location);
                    e.extra = sv.location;
                    out.add(e);
                }
                // Servidores añadidos a mano (guardados como acceso directo a su raíz)
                for (Db.Shortcut sc : db.shortcuts()) {
                    if (!"upnp".equals(sc.kind) || !"0".equals(sc.objectId) || seenCtl.contains(sc.location)) continue;
                    Entry e = new Entry(Entry.SERVER, sc.name, sc.location);
                    e.icon = R.drawable.ic_dns;
                    e.subtitle = "Añadido a mano  ·  " + host(sc.location);
                    out.add(e);
                }
                Entry add = new Entry(Entry.ACTION, "Añadir servidor por IP", "upnp_add");
                add.icon = R.drawable.ic_add;
                add.subtitle = "Si tu servidor no aparece solo: Plex, Jellyfin, Kodi, MiniDLNA, NAS…";
                out.add(add);
                break;
            }
            case K_SMB: {
                Set<String> savedHosts = new HashSet<>();
                for (Db.SmbServer sv : db.smbServers()) {
                    savedHosts.add(sv.host.toLowerCase(Locale.ROOT));
                    Entry e = new Entry(Entry.SMB_SERVER, sv.name, sv.rootUrl());
                    e.icon = R.drawable.ic_lan;
                    e.obj = sv;
                    e.subtitle = sv.host + "  ·  " + (sv.guest || sv.user == null || sv.user.isEmpty()
                            ? "Invitado" : sv.user);
                    out.add(e);
                }
                for (Smb.Host h : Smb.discover(350)) {
                    if (savedHosts.contains(h.ip.toLowerCase(Locale.ROOT))
                            || (h.name != null && savedHosts.contains(h.name.toLowerCase(Locale.ROOT)))) continue;
                    Entry e = new Entry(Entry.SMB_SERVER, h.name != null ? h.name : h.ip, "smb://" + h.ip + "/");
                    e.icon = R.drawable.ic_lan;
                    e.extra = h.ip;
                    e.subtitle = "Encontrado en tu red  ·  " + h.ip;
                    out.add(e);
                }
                Entry add = new Entry(Entry.ACTION, "Añadir equipo", "smb_add");
                add.icon = R.drawable.ic_add;
                add.subtitle = "Por nombre o IP: PC con Windows, Mac, NAS, router con disco…";
                out.add(add);
                Entry find = new Entry(Entry.ACTION, "Buscar bibliotecas en el NAS", "nas_find");
                find.icon = R.drawable.ic_movie;
                find.subtitle = "Añade tus carpetas de películas y series a la biblioteca. "
                        + "También: mantén pulsada una carpeta";
                out.add(find);
                break;
            }
            case K_SMB_DIR: {
                boolean hidden = prefs.showHidden();
                for (Smb.Item it : Smb.list(Smb.contextFor(this, s.arg), s.arg)) {
                    if (!hidden && it.name.startsWith(".")) continue;
                    if (it.dir) {
                        Entry e = new Entry(Entry.SMB_DIR, it.name, it.url);
                        e.icon = it.share ? R.drawable.ic_storage : R.drawable.ic_folder;
                        e.date = it.date;
                        e.subtitle = it.share ? "Recurso compartido" : (it.date > 0 ? dateFmt(it.date) : "Carpeta");
                        out.add(e);
                    } else {
                        int dot = it.name.lastIndexOf('.');
                        String ext = dot > 0 ? it.name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
                        if (!VIDEO_EXT.contains(ext)) continue;
                        Entry e = new Entry(Entry.SMB_FILE, it.name, it.url);
                        e.icon = R.drawable.ic_film;
                        e.thumbPath = it.url;
                        e.date = it.date;
                        e.size = it.size;
                        e.subtitle = Formatter.formatShortFileSize(this, it.size) + "  ·  " + dateFmt(it.date);
                        out.add(e);
                    }
                }
                break;
            }
            case K_UPNP_DIR:
                for (Upnp.Item it : Upnp.browse(s.arg, s.arg2)) {
                    if (it.container) {
                        Entry e = new Entry(Entry.CONTAINER, it.title, it.id);
                        e.icon = R.drawable.ic_folder;
                        e.thumbUrl = it.thumb;
                        e.subtitle = it.childCount > 0 ? plural(it.childCount, "elemento", "elementos") : "Carpeta";
                        out.add(e);
                    } else {
                        Entry e = new Entry(Entry.NET_VIDEO, it.title, it.url);
                        e.icon = R.drawable.ic_film;
                        e.thumbUrl = it.thumb;
                        e.durationMs = it.durationMs;
                        e.size = it.size;
                        e.subtitle = it.size > 0 ? Formatter.formatShortFileSize(this, it.size) : "Vídeo en red";
                        out.add(e);
                    }
                }
                break;
        }
        return out;
    }

    // ================================================================ filtro, orden y cabecera

    private void applyFilter(boolean animate) {
        shown.clear();
        String q = query.trim().toLowerCase(Locale.ROOT);
        for (Entry e : base) {
            if (q.isEmpty() || e.type == Entry.ACTION || e.title.toLowerCase(Locale.ROOT).contains(q)
                    || (e.video != null && e.video.name.toLowerCase(Locale.ROOT).contains(q))) {
                shown.add(e);
            }
        }
        int kind = top().kind;
        if (isSortable(kind)) {
            final Collator col = Collator.getInstance();
            col.setStrength(Collator.PRIMARY);
            Comparator<Entry> cmp;
            if (sortBy == 1) cmp = (a, b) -> col.compare(a.title, b.title);
            else if (sortBy == 2) cmp = (a, b) -> Long.compare(a.size, b.size);
            else cmp = (a, b) -> Long.compare(a.date, b.date);
            final Comparator<Entry> dir = asc ? cmp : Collections.reverseOrder(cmp);
            if (kind == K_FILES || kind == K_SMB_DIR) {
                Collections.sort(shown, (a, b) -> {
                    boolean da = !a.isPlayable(), dbb = !b.isPlayable();
                    if (da != dbb) return da ? -1 : 1;
                    if (da && sortBy == 2) return col.compare(a.title, b.title);
                    return dir.compare(a, b);
                });
            } else {
                Collections.sort(shown, dir);
            }
        }
        adapter.notifyDataSetChanged();
        if (animate) grid.scheduleLayoutAnimation();
        updateChrome();
        updateEmpty();
    }

    private void updateChrome() {
        Screen s = top();
        boolean selecting = !selected.isEmpty();
        titleRow.setVisibility(selecting ? View.GONE : View.VISIBLE);
        selRow.setVisibility(selecting ? View.VISIBLE : View.GONE);
        search.setVisibility(selecting ? View.GONE : View.VISIBLE);
        tabsBox.setVisibility(!selecting && s.kind == K_ALL && stack.size() == 1 ? View.VISIBLE : View.GONE);
        chipsScroll.setVisibility(!selecting && isSortable(s.kind) ? View.VISIBLE : View.GONE);

        boolean nested = stack.size() > 1;
        // Con el menú fijo de tablet el botón de menú sobra; solo queda «Atrás» dentro de carpetas
        btnNav.setVisibility(wide && !nested ? View.GONE : View.VISIBLE);
        btnNav.setImageResource(nested ? R.drawable.ic_arrow_back : R.drawable.ic_menu);
        btnNav.setContentDescription(nested ? "Atrás" : "Menú");
        title.setText(screenTitle(s));
        title.setTextSize(nested ? 28 : 34);
        subtitle.setText(screenSubtitle(s));
        search.setHint(searchHint(s));
        btnView.setImageResource(gridMode ? R.drawable.ic_list : R.drawable.ic_grid);

        int action = 0;
        String desc = null;
        switch (s.kind) {
            case K_UPNP:
                action = R.drawable.ic_refresh;
                desc = "Buscar de nuevo";
                break;
            case K_UPNP_DIR:
            case K_SMB_DIR:
                action = R.drawable.ic_star;
                desc = "Guardar acceso directo";
                break;
            case K_SMB:
                action = R.drawable.ic_add;
                desc = "Añadir equipo";
                break;
            case K_FILES:
                if (s.arg != null) {
                    action = R.drawable.ic_star;
                    desc = "Guardar acceso directo";
                }
                break;
            case K_PLAYLISTS:
                action = R.drawable.ic_add;
                desc = "Nueva lista";
                break;
            case K_PLAYLIST:
            case K_SEASON:
            case K_SHOW:
            case K_FOLDER:
            case K_MOVIES:
                action = R.drawable.ic_play;
                desc = "Reproducir todo";
                break;
        }
        btnAction.setVisibility(action != 0 ? View.VISIBLE : View.GONE);
        if (action != 0) {
            btnAction.setImageResource(action);
            btnAction.setContentDescription(desc);
        }
    }

    private String screenTitle(Screen s) {
        switch (s.kind) {
            case K_ALL: return "Vídeo";
            case K_MOVIES: return "Películas";
            case K_SERIES: return "Series";
            case K_ADDED: return "Recién añadido";
            case K_WATCHED: return "Recién visto";
            case K_PLAYLISTS: return "Listas";
            case K_UNINDEXED: return "No indexados";
            case K_UPNP: return "Servidores";
            case K_SMB: return "Red local";
            case K_SHORTCUTS: return "Accesos directos";
            case K_FILES: return s.arg == null ? "Almacenamiento" : (s.title != null ? s.title : new File(s.arg).getName());
            default: return s.title != null ? s.title : "";
        }
    }

    private String screenSubtitle(Screen s) {
        int n = 0;
        for (Entry e : base) if (e.type != Entry.ACTION) n++;
        switch (s.kind) {
            case K_ALL:
                if (allTab == 1) return plural(n, "carpeta", "carpetas");
                long total = 0;
                for (VideoItem v : all) total += v.size;
                return plural(all.size(), "vídeo", "vídeos") + "  ·  " + Formatter.formatShortFileSize(this, total);
            case K_MOVIES: return plural(n, "película", "películas");
            case K_SERIES: return plural(n, "serie", "series");
            case K_SHOW: return plural(n, "temporada", "temporadas");
            case K_SEASON: return plural(n, "episodio", "episodios");
            case K_ADDED: return "Últimos " + prefs.recentDays() + " días  ·  " + plural(n, "vídeo", "vídeos");
            case K_PLAYLISTS: return plural(n, "lista", "listas");
            case K_UPNP: return loading.getVisibility() == View.VISIBLE ? "Buscando en tu red…"
                    : plural(n, "servidor", "servidores") + " en tu red";
            case K_UPNP_DIR: return s.arg2 != null && s.arg2.equals("0") ? "Servidor multimedia" : plural(n, "elemento", "elementos");
            case K_SHORTCUTS: return plural(n, "acceso directo", "accesos directos");
            case K_SMB: return loading.getVisibility() == View.VISIBLE ? "Buscando equipos en tu red…"
                    : plural(n, "equipo", "equipos") + " en tu red";
            case K_SMB_DIR: return s.arg.substring(6);
            case K_FILES: return s.arg == null ? "Elige un almacenamiento" : s.arg;
            default: return plural(n, "vídeo", "vídeos");
        }
    }

    private String searchHint(Screen s) {
        switch (s.kind) {
            case K_ALL: return allTab == 1 ? "Buscar carpetas" : "Buscar vídeos";
            case K_MOVIES: return "Buscar películas";
            case K_SERIES: return "Buscar series";
            case K_PLAYLISTS: return "Buscar listas";
            case K_FILES: return "Filtrar esta carpeta";
            case K_UPNP: return "Filtrar servidores";
            case K_SMB: return "Filtrar equipos";
            case K_SMB_DIR: return "Filtrar esta carpeta";
            default: return "Buscar en " + screenTitle(s);
        }
    }

    private void updateEmpty() {
        Screen s = top();
        boolean isEmpty = shown.isEmpty() && loading.getVisibility() != View.VISIBLE;
        emptyBox.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        emptyButton.setVisibility(View.GONE);
        if (!isEmpty) return;
        int icon = R.drawable.ic_video_library;
        String text;
        if (!query.trim().isEmpty()) {
            text = "Sin resultados para «" + query.trim() + "»";
            icon = R.drawable.ic_search;
        } else if (lastError != null) {
            text = lastError;
            icon = R.drawable.ic_info;
            emptyButton("Reintentar", () -> render(true));
        } else if (dependsOnLibrary(s.kind) && !hasMediaPermission()) {
            text = "Para mostrar tus vídeos, la app necesita permiso para acceder a ellos.";
            icon = R.drawable.ic_folder;
            emptyButton("Permitir acceso", this::askPermission);
        } else {
            switch (s.kind) {
                case K_MOVIES:
                    icon = R.drawable.ic_movie;
                    text = "No se detectaron películas.\nSe reconocen por el año en el nombre (p. ej. «Titanic 1997.mkv») o por durar más de 45 minutos.";
                    break;
                case K_SERIES:
                    icon = R.drawable.ic_tv;
                    text = "No se detectaron series.\nSe reconocen por nombres como «Serie S01E02.mkv» o «Serie 1x02.mp4».";
                    break;
                case K_ADDED:
                    icon = R.drawable.ic_new;
                    text = "No hay vídeos añadidos en los últimos " + prefs.recentDays() + " días";
                    break;
                case K_WATCHED:
                    icon = R.drawable.ic_history;
                    text = "Aún no has visto nada.\nLos vídeos que reproduzcas aparecerán aquí con su progreso.";
                    break;
                case K_PLAYLIST:
                    icon = R.drawable.ic_playlist;
                    text = "Esta lista está vacía.\nMantén pulsado un vídeo y usa «Añadir a una lista».";
                    break;
                case K_UNINDEXED:
                    icon = R.drawable.ic_unindexed;
                    text = "Todos tus vídeos están clasificados";
                    break;
                case K_SHORTCUTS:
                    icon = R.drawable.ic_link;
                    text = "Aún no tienes accesos directos.\nAbre una carpeta de un servidor o del almacenamiento y pulsa la estrella.";
                    break;
                case K_UPNP:
                    icon = R.drawable.ic_dns;
                    text = "No se encontraron servidores multimedia.\nComprueba que estás en la misma Wi‑Fi que tu PC, tele o NAS.";
                    emptyButton("Buscar de nuevo", () -> render(true));
                    break;
                case K_SMB_DIR:
                    icon = R.drawable.ic_lan;
                    text = "No hay vídeos ni carpetas aquí";
                    break;
                case K_FILES:
                    icon = R.drawable.ic_storage;
                    if (!Environment.isExternalStorageManager()) {
                        text = "Para explorar el almacenamiento, permite el «Acceso a todos los archivos».";
                        emptyButton("Permitir acceso", this::openAllFilesSettings);
                    } else {
                        text = "No hay vídeos ni carpetas aquí";
                    }
                    break;
                default:
                    text = "Todavía no hay vídeos";
            }
        }
        emptyIcon.setImageResource(icon);
        emptyText.setText(text);
    }

    private void emptyButton(String label, final Runnable r) {
        emptyButton.setText(label);
        emptyButton.setVisibility(View.VISIBLE);
        emptyButton.setOnClickListener(v -> r.run());
    }

    private void setSort(int s) {
        if (sortBy == s) return;
        sortBy = s;
        prefs.put("sortBy", s);
        updateChips();
        applyFilter(true);
    }

    private void updateChips() {
        styleChip(chipDate, sortBy == 0);
        styleChip(chipTitle, sortBy == 1);
        styleChip(chipSize, sortBy == 2);
        int k = top().kind;
        boolean groups = k == K_SERIES || (k == K_ALL && allTab == 1);
        chipSize.setText(groups ? "Cantidad" : "Tamaño");
        chipTitle.setText(k == K_FILES ? "Nombre" : "Título");
        chipOrder.setText(asc ? "Ascendente" : "Descendente");
        chipOrder.setCompoundDrawablesRelativeWithIntrinsicBounds(asc ? R.drawable.ic_arrow_up
                : R.drawable.ic_arrow_down, 0, 0, 0);
        chipOrder.setCompoundDrawableTintList(ColorStateList.valueOf(getColor(R.color.on_surface_variant)));
    }

    private void styleChip(TextView chip, boolean on) {
        chip.setBackgroundResource(on ? R.drawable.bg_chip_on : R.drawable.bg_chip_off);
        chip.setTextColor(getColor(on ? R.color.on_secondary_container : R.color.on_surface_variant));
        chip.setCompoundDrawablesRelativeWithIntrinsicBounds(on ? R.drawable.ic_check : 0, 0, 0, 0);
        chip.setCompoundDrawablePadding(dp(6));
        chip.setCompoundDrawableTintList(ColorStateList.valueOf(getColor(R.color.on_secondary_container)));
    }

    private void selectTab(int t) {
        if (allTab == t) return;
        allTab = t;
        prefs.put("tab", t);
        moveTabIndicator(true);
        clearSearchSilently();
        updateChips();
        render(true);
        grid.setSelection(0);
    }

    private void moveTabIndicator(boolean animate) {
        int inner = tabsBox.getWidth() - tabsBox.getPaddingLeft() - tabsBox.getPaddingRight();
        if (inner <= 0) return;
        int half = inner / 2;
        ViewGroup.LayoutParams lp = tabIndicator.getLayoutParams();
        if (lp.width != half) {
            lp.width = half;
            tabIndicator.setLayoutParams(lp);
        }
        boolean rtl = tabsBox.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        float target = (allTab == 1) != rtl ? half : 0;
        if (animate) {
            tabIndicator.animate().translationX(target).setDuration(420)
                    .setInterpolator(new OvershootInterpolator(1.4f)).start();
        } else {
            tabIndicator.setTranslationX(target);
        }
        styleTab(tabVideos, allTab == 0);
        styleTab(tabFolders, allTab == 1);
    }

    private void styleTab(TextView tv, boolean on) {
        int c = getColor(on ? R.color.on_primary : R.color.on_surface_variant);
        tv.setTextColor(c);
        tv.setCompoundDrawableTintList(ColorStateList.valueOf(c));
    }

    private void showLoading(boolean show) {
        if (show) {
            loading.setVisibility(View.VISIBLE);
            emptyBox.setVisibility(View.GONE);
            if (loadingAnim == null) {
                loadingAnim = ObjectAnimator.ofFloat(loading, View.ROTATION, 0f, 360f);
                loadingAnim.setDuration(1400);
                loadingAnim.setRepeatCount(ValueAnimator.INFINITE);
                loadingAnim.setInterpolator(new LinearInterpolator());
            }
            if (!loadingAnim.isStarted()) loadingAnim.start();
        } else {
            loading.setVisibility(View.GONE);
            if (loadingAnim != null) loadingAnim.cancel();
        }
    }

    // ================================================================ acciones de cabecera

    private void onHeaderAction() {
        final Screen s = top();
        switch (s.kind) {
            case K_UPNP:
                render(true);
                break;
            case K_UPNP_DIR:
                askName("Guardar acceso directo", screenTitle(s), name -> {
                    io.execute(() -> db.addShortcut(name, "upnp", s.arg, s.arg2));
                    toast("Acceso directo guardado");
                });
                break;
            case K_FILES:
                askName("Guardar acceso directo", new File(s.arg).getName(), name -> {
                    io.execute(() -> db.addShortcut(name, "file", s.arg, null));
                    toast("Acceso directo guardado");
                });
                break;
            case K_SMB_DIR:
                askName("Guardar acceso directo", screenTitle(s), name -> {
                    io.execute(() -> db.addShortcut(name, "smb", s.arg, null));
                    toast("Acceso directo guardado");
                });
                break;
            case K_SMB:
                editSmbServer(null, "", false, srv -> openSmbServer(srv.name, srv.rootUrl()));
                break;
            case K_PLAYLISTS:
                newPlaylist(null);
                break;
            default: {
                List<Entry> playable = new ArrayList<>();
                for (Entry e : shown) if (e.isPlayable()) playable.add(e);
                if (!playable.isEmpty()) play(playable, 0);
            }
        }
    }

    // ================================================================ clics

    private void onItemClick(int pos) {
        if (pos < 0 || pos >= shown.size()) return;
        Entry e = shown.get(pos);
        if (!selected.isEmpty()) {
            if (e.isPlayable()) toggle(e);
            return;
        }
        Screen s;
        switch (e.type) {
            case Entry.VIDEO:
            case Entry.FILE:
            case Entry.SMB_FILE:
            case Entry.NET_VIDEO: {
                List<Entry> playable = new ArrayList<>();
                int idx = 0;
                for (Entry x : shown) {
                    if (!x.isPlayable()) continue;
                    if (x == e) idx = playable.size();
                    playable.add(x);
                }
                play(playable, idx);
                return;
            }
            case Entry.FOLDER:
                s = new Screen(K_FOLDER);
                s.arg = e.key;
                s.title = e.title;
                if (lockedBuckets.contains(e.key) && !privateUnlocked) {
                    final Screen target = s;
                    authenticate("Abrir «" + e.title + "»", () -> {
                        privateUnlocked = true;
                        applyLock();
                        computeCounts();
                        buildDrawer();
                        push(target);
                    });
                    return;
                }
                break;
            case Entry.SHOW:
                if ("1".equals(e.extra)) {
                    s = new Screen(K_SEASON);
                    s.arg = e.key;
                    s.title = e.title;
                    s.arg2 = null;
                } else {
                    s = new Screen(K_SHOW);
                    s.arg = e.key;
                    s.title = e.title;
                }
                break;
            case Entry.SEASON:
                s = new Screen(K_SEASON);
                s.arg = top().arg;
                s.arg2 = e.key;
                s.title = top().title + " · " + e.title;
                break;
            case Entry.PLAYLIST:
                s = new Screen(K_PLAYLIST);
                s.arg = e.key;
                s.title = e.title;
                break;
            case Entry.ACTION:
                if ("upnp_add".equals(e.key)) addUpnpServer();
                else if ("smb_add".equals(e.key))
                    editSmbServer(null, "", false, srv -> openSmbServer(srv.name, srv.rootUrl()));
                else if ("nas_find".equals(e.key)) NasLibrary.find(this);
                else newPlaylist(null);
                return;
            case Entry.SMB_SERVER:
                if (e.obj == null) {
                    // Equipo encontrado en la red: primero se prueba como invitado
                    final String ip = e.extra, name = e.title;
                    io.execute(() -> {
                        Db.SmbServer srv = new Db.SmbServer();
                        srv.name = name;
                        srv.host = ip;
                        srv.guest = true;
                        db.saveSmbServer(srv);
                        main.post(() -> openSmbServer(name, srv.rootUrl()));
                    });
                    return;
                }
                s = new Screen(K_SMB_DIR);
                s.arg = e.key;
                s.title = e.title;
                break;
            case Entry.SMB_DIR:
                s = new Screen(K_SMB_DIR);
                s.arg = e.key;
                s.title = e.title;
                break;
            case Entry.STORAGE:
            case Entry.DIR:
                s = new Screen(K_FILES);
                s.arg = e.key;
                s.title = e.title;
                break;
            case Entry.SERVER:
                s = new Screen(K_UPNP_DIR);
                s.arg = e.key;
                s.arg2 = "0";
                s.title = e.title;
                break;
            case Entry.CONTAINER:
                s = new Screen(K_UPNP_DIR);
                s.arg = top().arg;
                s.arg2 = e.key;
                s.title = e.title;
                break;
            case Entry.SHORTCUT:
                if ("file".equals(e.extra)) {
                    s = new Screen(K_FILES);
                    s.arg = e.extra2;
                    s.title = e.title;
                } else if ("smb".equals(e.extra)) {
                    s = new Screen(K_SMB_DIR);
                    s.arg = e.extra2;
                    s.title = e.title;
                } else {
                    Db.Shortcut sc = (Db.Shortcut) e.obj;
                    s = new Screen(K_UPNP_DIR);
                    s.arg = sc.location;
                    s.arg2 = sc.objectId;
                    s.title = e.title;
                }
                break;
            default:
                return;
        }
        push(s);
    }

    private boolean onItemLongClick(int pos) {
        if (pos < 0 || pos >= shown.size()) return false;
        final Entry e = shown.get(pos);
        hideKeyboard();
        if (e.isPlayable()) {
            toggle(e);
            return true;
        }
        if (e.type == Entry.SMB_SERVER && e.obj != null) {
            final Db.SmbServer srv = (Db.SmbServer) e.obj;
            new AlertDialog.Builder(this).setTitle(e.title)
                    .setItems(new String[]{"Editar usuario y contraseña", "Eliminar equipo"}, (d, w) -> {
                        if (w == 0) editSmbServer(srv, srv.host, false, x -> render(false));
                        else confirm("¿Eliminar «" + srv.name + "»?", "Se olvidan su usuario y contraseña.", () ->
                                io.execute(() -> {
                                    db.deleteSmbServer(srv.id);
                                    main.post(() -> render(false));
                                }));
                    }).show();
            return true;
        }
        if (e.type == Entry.SMB_DIR) {
            NasLibrary.askAdd(this, e.key, e.title);
            return true;
        }
        if (e.type == Entry.FOLDER) {
            final boolean locked = lockedBuckets.contains(e.key);
            new AlertDialog.Builder(this).setTitle(e.title)
                    .setItems(new String[]{locked ? "Quitar protección" : "Proteger con huella"}, (d, w) ->
                            authenticate(locked ? "Quitar protección" : "Proteger «" + e.title + "»", () -> {
                                prefs.setFolderLocked(e.key, !locked);
                                toast(locked ? "Carpeta desprotegida"
                                        : "Carpeta protegida: sus vídeos se ocultan en la biblioteca");
                                refreshLock();
                            })).show();
            return true;
        }
        if (e.type == Entry.PLAYLIST) {
            new AlertDialog.Builder(this).setTitle(e.title)
                    .setItems(new String[]{"Reproducir", "Renombrar", "Eliminar lista"}, (d, w) -> {
                        final long id = Long.parseLong(e.key);
                        if (w == 0) {
                            final Map<String, VideoItem> lib = byUri;
                            net.execute(() -> {
                                List<Entry> list = new ArrayList<>();
                                for (Db.PlaylistItem it : db.playlistItems(id))
                                    list.add(entryForUri(it.uri, it.title, it.extra, lib));
                                main.post(() -> {
                                    if (!list.isEmpty()) play(list, 0);
                                });
                            });
                        } else if (w == 1) {
                            askName("Renombrar lista", e.title, name -> io.execute(() -> {
                                db.renamePlaylist(id, name);
                                main.post(() -> render(false));
                            }));
                        } else {
                            confirm("¿Eliminar la lista «" + e.title + "»?", "Los vídeos no se borran.", () ->
                                    io.execute(() -> {
                                        db.deletePlaylist(id);
                                        main.post(() -> render(false));
                                    }));
                        }
                    }).show();
            return true;
        }
        if (e.type == Entry.SHORTCUT) {
            final Db.Shortcut sc = (Db.Shortcut) e.obj;
            new AlertDialog.Builder(this).setTitle(e.title)
                    .setItems(new String[]{"Renombrar", "Eliminar acceso directo"}, (d, w) -> {
                        if (w == 0) {
                            askName("Renombrar", e.title, name -> io.execute(() -> {
                                db.renameShortcut(sc.id, name);
                                main.post(() -> render(false));
                            }));
                        } else {
                            io.execute(() -> {
                                db.deleteShortcut(sc.id);
                                main.post(() -> render(false));
                            });
                        }
                    }).show();
            return true;
        }
        return false;
    }

    // ================================================================ reproducción

    private void play(List<Entry> list, int idx) {
        if (list.isEmpty()) return;
        launchingPlayer = true;
        Entry e = list.get(idx);
        if (prefs.player() == Prefs.PLAYER_SAMSUNG && e.type == Entry.VIDEO) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(e.video.uri, e.video.mime != null ? e.video.mime : "video/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent samsung = new Intent(i).setPackage(SAMSUNG_PLAYER);
            final Entry fe = e;
            io.execute(() -> db.saveProgress(fe.playUri(), fe.title, 0, fe.durationMs, false, fe.localPath()));
            try {
                startActivity(samsung.resolveActivity(getPackageManager()) != null ? samsung
                        : Intent.createChooser(i, "Reproducir con"));
            } catch (ActivityNotFoundException ex) {
                toast("No hay ninguna app para reproducir este vídeo.");
            }
            return;
        }
        // Limita la cola a 400 elementos alrededor del vídeo elegido
        int from = Math.max(0, idx - 200), to = Math.min(list.size(), from + 400);
        int n = to - from;
        String[] uris = new String[n], titles = new String[n], paths = new String[n];
        for (int i = 0; i < n; i++) {
            Entry x = list.get(from + i);
            uris[i] = x.playUri();
            titles[i] = x.title;
            paths[i] = x.type == Entry.NET_VIDEO ? x.thumbUrl : x.localPath();
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.putExtra(PlayerActivity.EXTRA_URIS, uris);
        i.putExtra(PlayerActivity.EXTRA_TITLES, titles);
        i.putExtra(PlayerActivity.EXTRA_PATHS, paths);
        i.putExtra(PlayerActivity.EXTRA_INDEX, idx - from);
        startActivity(i);
    }

    // ================================================================ selección

    private void toggle(Entry e) {
        if (!selected.remove(e.key)) selected.add(e.key);
        updateSelectionUi();
    }

    private void exitSelection() {
        if (selected.isEmpty()) return;
        selected.clear();
        updateSelectionUi();
    }

    private List<Entry> selectedEntries() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : shown) if (selected.contains(e.key)) out.add(e);
        return out;
    }

    private List<VideoItem> selectedVideos() {
        List<VideoItem> out = new ArrayList<>();
        for (Entry e : selectedEntries()) if (e.type == Entry.VIDEO) out.add(e.video);
        return out;
    }

    private void updateSelectionUi() {
        boolean selecting = !selected.isEmpty();
        int n = selected.size();
        selCount.setText(n == 1 ? "1 seleccionado" : n + " seleccionados");
        if (selecting != toolbarShown) {
            toolbarShown = selecting;
            if (selecting) {
                toolbar.animate().cancel();
                toolbar.setVisibility(View.VISIBLE);
                toolbar.setTranslationY(dp(140));
                toolbar.setScaleX(0.8f);
                toolbar.animate().translationY(0).scaleX(1f).setDuration(420)
                        .setInterpolator(new OvershootInterpolator(1.1f)).start();
            } else {
                toolbar.animate().translationY(dp(140)).scaleX(0.8f).setDuration(220)
                        .setInterpolator(new DecelerateInterpolator())
                        .withEndAction(() -> toolbar.setVisibility(View.GONE)).start();
            }
            applyGridPadding();
        }
        updateChrome();
        adapter.notifyDataSetChanged();
    }

    private void setupToolbar() {
        findViewById(R.id.tb_play).setOnClickListener(v -> {
            List<Entry> sel = selectedEntries();
            exitSelection();
            if (!sel.isEmpty()) play(sel, 0);
        });
        findViewById(R.id.tb_playlist).setOnClickListener(v -> {
            final List<Entry> sel = selectedEntries();
            exitSelection();
            addToPlaylist(sel);
        });
        findViewById(R.id.tb_share).setOnClickListener(v -> {
            share(selectedVideos());
            exitSelection();
        });
        findViewById(R.id.tb_delete).setOnClickListener(v -> {
            List<VideoItem> vids = selectedVideos();
            if (vids.isEmpty()) {
                toast("Solo se pueden eliminar vídeos del dispositivo");
                return;
            }
            trash(vids);
            exitSelection();
        });
        findViewById(R.id.tb_more).setOnClickListener(this::showMoreMenu);
        for (int id : new int[]{R.id.tb_play, R.id.tb_playlist, R.id.tb_share, R.id.tb_more, R.id.tb_delete}) {
            findViewById(id).setOnLongClickListener(v -> {
                toast(String.valueOf(v.getContentDescription()));
                return true;
            });
        }
    }

    private void showMoreMenu(View anchor) {
        final List<Entry> sel = selectedEntries();
        final List<VideoItem> vids = selectedVideos();
        final int kind = top().kind;
        PopupMenu pm = new PopupMenu(this, anchor, Gravity.TOP);
        Menu m = pm.getMenu();
        if (vids.size() == 1 && sel.size() == 1) m.add(0, 1, 0, "Renombrar");
        if (!vids.isEmpty()) {
            m.add(0, 2, 1, "Mover a carpeta");
            m.add(0, 3, 2, "Copiar a carpeta");
        }
        if (sel.size() == 1 && sel.get(0).type == Entry.VIDEO) m.add(0, 4, 3, "Detalles");
        m.add(0, 5, 4, "Marcar como visto");
        m.add(0, 6, 5, "Marcar como no visto");
        if (kind == K_PLAYLIST) m.add(0, 7, 6, "Quitar de la lista");
        if (kind == K_WATCHED) m.add(0, 8, 7, "Quitar del historial");
        final ArrayList<String> dlUris = new ArrayList<>(), dlTitles = new ArrayList<>();
        for (Entry e : sel) {
            if (e.type == Entry.SMB_FILE || e.type == Entry.NET_VIDEO) {
                dlUris.add(e.playUri());
                dlTitles.add(e.title);
            }
        }
        if (!dlUris.isEmpty()) m.add(0, 9, 8, "Descargar al teléfono");
        pm.setOnMenuItemClickListener(item -> {
            exitSelection();
            switch (item.getItemId()) {
                case 9:
                    if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED)
                        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 77);
                    DownloadService.enqueue(this, dlUris, dlTitles);
                    toast(dlUris.size() == 1 ? "Descargando a Películas/Vídeo…"
                            : "Descargando " + dlUris.size() + " vídeos a Películas/Vídeo…");
                    break;
                case 1:
                    rename(vids.get(0));
                    break;
                case 2:
                    chooseFolder("Mover a", target -> move(vids, target));
                    break;
                case 3:
                    chooseFolder("Copiar a", target -> copy(vids, target));
                    break;
                case 4:
                    details(sel.get(0).video);
                    break;
                case 5:
                case 6: {
                    final boolean watched = item.getItemId() == 5;
                    io.execute(() -> {
                        for (Entry e : sel) {
                            if (watched) db.saveProgress(e.playUri(), e.title, 0, e.durationMs, true, e.localPath());
                            else db.removeProgress(e.playUri());
                        }
                        final Map<String, Db.Progress> p = db.allProgress();
                        main.post(() -> {
                            progress = p;
                            if (kind == K_WATCHED) render(false);
                            else adapter.notifyDataSetChanged();
                        });
                    });
                    break;
                }
                case 7: {
                    final long id = Long.parseLong(top().arg);
                    final List<String> uris = new ArrayList<>();
                    for (Entry e : sel) uris.add(e.playUri());
                    io.execute(() -> {
                        db.removeFromPlaylist(id, uris);
                        main.post(() -> render(false));
                    });
                    break;
                }
                case 8:
                    io.execute(() -> {
                        for (Entry e : sel) db.removeProgress(e.playUri());
                        main.post(() -> render(false));
                    });
                    break;
            }
            return true;
        });
        pm.show();
    }

    // ================================================================ listas

    interface NameCallback {
        void onName(String name);
    }

    private void newPlaylist(final List<Entry> addAfter) {
        askName("Nueva lista", "", name -> io.execute(() -> {
            long id = db.createPlaylist(name);
            int added = addAfter != null ? db.addToPlaylist(id, toItems(addAfter)) : 0;
            main.post(() -> {
                toast(addAfter != null ? plural(added, "vídeo añadido", "vídeos añadidos") + " a «" + name + "»"
                        : "Lista creada");
                if (top().kind == K_PLAYLISTS) render(false);
            });
        }));
    }

    private List<String[]> toItems(List<Entry> entries) {
        List<String[]> items = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.isPlayable()) continue;
            items.add(new String[]{e.playUri(), e.title, e.type == Entry.NET_VIDEO ? e.thumbUrl : null});
        }
        return items;
    }

    private void addToPlaylist(final List<Entry> entries) {
        net.execute(() -> {
            final List<Db.Playlist> lists = db.playlists();
            main.post(() -> {
                String[] labels = new String[lists.size() + 1];
                labels[0] = "＋  Nueva lista…";
                for (int i = 0; i < lists.size(); i++)
                    labels[i + 1] = lists.get(i).name + "   ·   " + lists.get(i).count;
                new AlertDialog.Builder(this).setTitle("Añadir a una lista")
                        .setItems(labels, (d, w) -> {
                            if (w == 0) {
                                newPlaylist(entries);
                                return;
                            }
                            final Db.Playlist p = lists.get(w - 1);
                            io.execute(() -> {
                                int added = db.addToPlaylist(p.id, toItems(entries));
                                main.post(() -> toast(plural(added, "vídeo añadido", "vídeos añadidos")
                                        + " a «" + p.name + "»"));
                            });
                        }).setNegativeButton("Cancelar", null).show();
            });
        });
    }

    // ================================================================ acciones de archivo

    private void share(List<VideoItem> sel) {
        if (sel.isEmpty()) {
            toast("Solo se pueden compartir vídeos del dispositivo");
            return;
        }
        Intent i;
        if (sel.size() == 1) {
            i = new Intent(Intent.ACTION_SEND);
            i.putExtra(Intent.EXTRA_STREAM, sel.get(0).uri);
        } else {
            ArrayList<Uri> uris = new ArrayList<>();
            for (VideoItem v : sel) uris.add(v.uri);
            i = new Intent(Intent.ACTION_SEND_MULTIPLE);
            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        i.setType("video/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Compartir"));
    }

    private void trash(List<VideoItem> sel) {
        List<Uri> uris = new ArrayList<>();
        for (VideoItem v : sel) uris.add(v.uri);
        try {
            PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, true);
            startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
        } catch (Exception e) {
            toast("No se pudo eliminar: " + e.getMessage());
        }
    }

    private void rename(final VideoItem v) {
        askName("Renombrar", v.baseName(), name -> {
            final String clean = sanitize(name);
            if (clean.isEmpty() || clean.equals(v.baseName())) return;
            final String newName = clean + v.extension();
            requestWrite(Collections.singletonList(v.uri), () -> {
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, newName);
                    getContentResolver().update(v.uri, cv, null, null);
                    toastAsync("Renombrado");
                } catch (Exception e) {
                    toastAsync("No se pudo renombrar: " + e.getMessage());
                }
            });
        });
    }

    interface FolderCallback {
        void onFolder(String relativePath);
    }

    private void chooseFolder(String dialogTitle, final FolderCallback cb) {
        final List<String> paths = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        labels.add("＋  Crear carpeta nueva");
        paths.add(null);
        TreeMap<String, String> folders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (VideoItem v : all) {
            String rp = v.relPath;
            if (rp.startsWith("DCIM/") || rp.startsWith("Movies/") || rp.startsWith("Pictures/"))
                folders.put(v.bucketName + "\u0000" + rp, rp);
        }
        for (Map.Entry<String, String> me : folders.entrySet()) {
            if (paths.contains(me.getValue())) continue;
            paths.add(me.getValue());
            labels.add(me.getKey().substring(0, me.getKey().indexOf('\u0000')) + "   ·   " + me.getValue());
        }
        new AlertDialog.Builder(this).setTitle(dialogTitle)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        askName("Carpeta nueva (en Movies)", "", name -> {
                            String n = sanitize(name);
                            if (!n.isEmpty()) cb.onFolder("Movies/" + n + "/");
                        });
                    } else cb.onFolder(paths.get(which));
                })
                .setNegativeButton("Cancelar", null).show();
    }

    private void move(final List<VideoItem> sel, final String target) {
        final List<VideoItem> todo = new ArrayList<>();
        final List<Uri> uris = new ArrayList<>();
        for (VideoItem v : sel) {
            if (!target.equals(v.relPath)) {
                todo.add(v);
                uris.add(v.uri);
            }
        }
        if (todo.isEmpty()) {
            toast("Ya están en esa carpeta");
            return;
        }
        requestWrite(uris, () -> {
            int ok = 0;
            for (VideoItem v : todo) {
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, target);
                    if (getContentResolver().update(v.uri, cv, null, null) > 0) ok++;
                } catch (Exception ignored) {
                }
            }
            toastAsync(ok + " de " + todo.size() + " movidos a " + target);
        });
    }

    private void copy(final List<VideoItem> sel, final String target) {
        toast("Copiando " + plural(sel.size(), "vídeo", "vídeos") + "…");
        final ContentResolver cr = getContentResolver();
        io.execute(() -> {
            int ok = 0;
            Uri collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            byte[] buf = new byte[256 * 1024];
            for (VideoItem v : sel) {
                Uri dst = null;
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, v.name);
                    if (v.mime != null) cv.put(MediaStore.MediaColumns.MIME_TYPE, v.mime);
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, target);
                    cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    dst = cr.insert(collection, cv);
                    if (dst == null) continue;
                    try (InputStream in = cr.openInputStream(v.uri); OutputStream out = cr.openOutputStream(dst)) {
                        if (in == null || out == null) throw new IllegalStateException("stream");
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(dst, done, null, null);
                    ok++;
                } catch (Exception e) {
                    if (dst != null) {
                        try {
                            cr.delete(dst, null, null);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            toastAsync(ok + " de " + sel.size() + " copiados a " + target);
        });
    }

    private void details(VideoItem v) {
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        StringBuilder sb = new StringBuilder();
        sb.append("Nombre\n").append(v.name).append("\n\n");
        sb.append("Ubicación\n").append(v.relPath).append("\n\n");
        sb.append("Tamaño\n").append(Formatter.formatFileSize(this, v.size)).append("\n\n");
        if (v.width > 0 && v.height > 0)
            sb.append("Resolución\n").append(v.width).append(" × ").append(v.height).append("\n\n");
        sb.append("Duración\n").append(PlayerActivity.fmt(v.durationMs)).append("\n\n");
        sb.append("Fecha\n").append(df.format(new Date(v.dateMs)));
        NameParser.Info i = infos.get(v.id);
        if (i != null && i.kind != NameParser.UNINDEXED) {
            sb.append("\n\nClasificado como\n").append(i.kind == NameParser.MOVIE ? "Película: " + i.title
                    : "Serie: " + i.title + " · T" + i.season + " E" + i.episode);
            if (prefs.posters() && !prefs.tmdbKey().isEmpty()) {
                boolean tv = i.kind != NameParser.MOVIE;
                Tmdb.Info ti = Tmdb.cached(this, i.title, tv ? 0 : i.year, tv);
                if (ti != null) {
                    if (ti.rating > 0)
                        sb.append("\n\nValoración (TMDb)\n").append(String.format(Locale.ROOT, "%.1f / 10", ti.rating));
                    if (ti.overview != null && !ti.overview.isEmpty()) sb.append("\n\nSinopsis\n").append(ti.overview);
                }
            }
        }
        String t = thumbs.tagsFor(v.id);
        if (t != null && !t.isEmpty()) sb.append("\n\nEtiquetas\n").append(t);
        new AlertDialog.Builder(this).setTitle("Detalles").setMessage(sb.toString())
                .setPositiveButton("Aceptar", null).show();
    }

    private void requestWrite(List<Uri> uris, Runnable onGranted) {
        try {
            PendingIntent pi = MediaStore.createWriteRequest(getContentResolver(), uris);
            pendingWrite = onGranted;
            startIntentSenderForResult(pi.getIntentSender(), REQ_WRITE, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException | RuntimeException e) {
            toast("No se pudo pedir permiso: " + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_WRITE) {
            Runnable r = pendingWrite;
            pendingWrite = null;
            if (resultCode == RESULT_OK && r != null) io.execute(r);
        } else if (requestCode == REQ_TRASH && resultCode == RESULT_OK) {
            toast("Movido a la papelera");
        }
    }

    // ================================================================ re-escanear, ayuda, permisos

    private void rescan() {
        toast("Buscando vídeos nuevos…");
        String[] dirs;
        StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
        List<String> list = new ArrayList<>();
        for (StorageVolume v : sm.getStorageVolumes()) {
            File d = v.getDirectory();
            if (d != null && Environment.MEDIA_MOUNTED.equals(v.getState())) list.add(d.getAbsolutePath());
        }
        dirs = list.toArray(new String[0]);
        final int[] pending = {dirs.length};
        MediaScannerConnection.scanFile(this, dirs, null, (path, uri) -> main.post(() -> {
            if (--pending[0] <= 0) {
                toast("Biblioteca actualizada");
                reloadLibrary(false);
            }
        }));
        main.postDelayed(() -> reloadLibrary(false), 4000);
        NasLibrary.scanStale(this, true);
    }

    private void showHelp() {
        String text = "Biblioteca\n"
                + "• Películas y Series se detectan por el nombre del archivo, sin internet: «Titanic 1997.mkv», "
                + "«Serie S01E02.mp4» o «Serie 1x02.mp4». Lo demás va a «No indexados».\n"
                + "• Mantén pulsado un vídeo para seleccionar: reproducir, añadir a una lista, compartir, mover, "
                + "copiar, renombrar o eliminar (va a la papelera 30 días).\n\n"
                + "Reproductor\n"
                + "• Toca dos veces a la izquierda o derecha para retroceder o avanzar.\n"
                + "• Desliza en horizontal para moverte por el vídeo; en vertical a la izquierda cambia el brillo y "
                + "a la derecha el volumen.\n"
                + "• Retoma donde lo dejaste, cambia velocidad, pista de audio, subtítulos .srt, formato de imagen, "
                + "bloqueo de pantalla y ventana flotante.\n\n"
                + "Red y archivos\n"
                + "• Almacenamiento necesita «Acceso a todos los archivos».\n"
                + "• Películas y series del NAS: en Red local (SMB) mantén pulsada una carpeta y elige «Añadir a "
                + "Películas» o «Añadir a Series», o usa «Buscar bibliotecas en el NAS». Se escanean solas cada "
                + "pocas horas; si el NAS está apagado, salen atenuadas.\n"
                + "• Servidores multimedia (UPnP/DLNA): Plex, Jellyfin, Kodi, Windows Media, NAS… en la misma Wi‑Fi.\n"
                + "• Guarda carpetas con la estrella para encontrarlas en «Accesos directos de red».";
        new AlertDialog.Builder(this).setTitle("Ayuda").setMessage(text).setPositiveButton("Entendido", null).show();
    }

    private boolean hasMediaPermission() {
        return checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermission() {
        if (askedOnce && !shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_VIDEO)) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        askedOnce = true;
        requestPermissions(new String[]{Manifest.permission.READ_MEDIA_VIDEO,
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"}, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            if (hasMediaPermission()) reloadLibrary(true);
            else updateEmpty();
        }
    }

    private void openAllFilesSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    // ================================================================ adaptador

    private final class ItemAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return shown.get(position).key != null ? shown.get(position).key.hashCode() : position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            int layout = gridMode ? R.layout.item_grid : R.layout.item_list;
            View v = convertView;
            if (v == null || !Integer.valueOf(layout).equals(v.getTag(R.id.card))) {
                v = LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);
                v.setTag(R.id.card, layout);
                WavyProgress wp = v.findViewById(R.id.progress);
                wp.setColors(getColor(R.color.primary), 0x80FFFFFF);
                wp.setStroke(3);
            }
            ImageView thumb = v.findViewById(R.id.thumb);
            ImageView icon = v.findViewById(R.id.folder_icon);
            ImageView check = v.findViewById(R.id.check);
            TextView titleV = v.findViewById(R.id.title);
            TextView sub = v.findViewById(R.id.subtitle);
            TextView duration = v.findViewById(R.id.duration);
            TextView tagsV = v.findViewById(R.id.tags);
            WavyProgress prog = v.findViewById(R.id.progress);

            if (gridMode) {
                View box = v.findViewById(R.id.thumb_box);
                int colW = grid.getColumnWidth();
                if (colW > 0) {
                    int h = Math.round((colW - dp(16)) * 0.62f);
                    ViewGroup.LayoutParams lp = box.getLayoutParams();
                    if (lp.height != h) {
                        lp.height = h;
                        box.setLayoutParams(lp);
                    }
                }
            }

            Entry e = shown.get(position);
            titleV.setText(e.title);
            String s = e.subtitle;
            if (gridMode && s != null && s.contains("\n")) s = s.substring(0, s.indexOf('\n'));
            sub.setText(s);
            sub.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);

            boolean hasThumb = thumbs.load(thumb, e);
            if (!hasThumb && e.icon != 0) {
                icon.setImageResource(e.icon);
                icon.setVisibility(View.VISIBLE);
                icon.setImageTintList(ColorStateList.valueOf(getColor(e.type == Entry.ACTION
                        ? R.color.on_primary_container : R.color.on_surface_variant)));
            } else {
                icon.setVisibility(View.GONE);
            }
            thumb.setBackgroundResource(e.type == Entry.ACTION ? R.drawable.bg_thumb_action : R.drawable.bg_thumb);

            if (e.durationMs > 0) {
                duration.setVisibility(View.VISIBLE);
                duration.setText(PlayerActivity.fmt(e.durationMs));
            } else if (e.type == Entry.FOLDER || e.type == Entry.SHOW || e.type == Entry.SEASON
                    || e.type == Entry.PLAYLIST) {
                duration.setVisibility(View.VISIBLE);
                duration.setText(String.valueOf(e.count));
            } else {
                duration.setVisibility(View.GONE);
            }

            Db.Progress p = e.isPlayable() ? progress.get(e.playUri()) : null;
            if (p != null && p.fraction() > 0.01f) {
                prog.setVisibility(View.VISIBLE);
                prog.setProgress(p.fraction());
            } else {
                prog.setVisibility(View.GONE);
            }

            if (e.type == Entry.VIDEO) {
                String t = thumbs.tagsFor(e.video.id);
                if (p != null && p.watched) t = (t == null || t.isEmpty()) ? "Visto" : "Visto · " + t;
                tagsV.setVisibility(t != null && !t.isEmpty() ? View.VISIBLE : View.GONE);
                if (t != null) tagsV.setText(t);
            } else if (p != null && p.watched) {
                tagsV.setVisibility(View.VISIBLE);
                tagsV.setText("Visto");
            } else {
                tagsV.setVisibility(View.GONE);
            }

            boolean isSel = selected.contains(e.key);
            check.setVisibility(isSel ? View.VISIBLE : View.GONE);
            v.setBackgroundResource(isSel ? R.drawable.bg_card_selected : R.drawable.bg_card);
            thumb.setAlpha(!selected.isEmpty() && !isSel ? 0.7f : 1f);
            v.setAlpha(e.dim ? 0.45f : 1f);
            return v;
        }
    }

    // ================================================================ utilidades

    private void askName(String dialogTitle, String initial, final NameCallback cb) {
        askText(dialogTitle, initial, "Nombre",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, cb);
    }

    private void askText(String dialogTitle, String initial, String hint, int inputType, final NameCallback cb) {
        final EditText et = new EditText(this);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setText(initial);
        et.selectAll();
        et.setTextSize(17);
        et.setTextColor(getColor(R.color.on_surface));
        et.setHintTextColor(getColor(R.color.on_surface_variant));
        et.setHint(hint);
        et.setBackgroundResource(R.drawable.bg_search);
        et.setPadding(dp(18), 0, dp(18), 0);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), dp(4));
        box.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        new AlertDialog.Builder(this).setTitle(dialogTitle).setView(box)
                .setPositiveButton("Aceptar", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (!n.isEmpty()) cb.onName(n);
                })
                .setNegativeButton("Cancelar", null).show();
        et.requestFocus();
        et.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(et, 0);
        }, 200);
    }

    // ================================================================ SMB y UPnP manual

    interface SmbCallback {
        void onSaved(Db.SmbServer s);
    }

    private void openSmbServer(String name, String url) {
        Screen s = new Screen(K_SMB_DIR);
        s.arg = url;
        s.title = name;
        if (top().kind == K_SMB_DIR && url.equals(top().arg)) render(true);
        else push(s);
    }

    private EditText field(LinearLayout box, String hint, String value, int inputType) {
        EditText et = new EditText(this);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setText(value == null ? "" : value);
        et.setHint(hint);
        et.setTextSize(16);
        et.setTextColor(getColor(R.color.on_surface));
        et.setHintTextColor(getColor(R.color.on_surface_variant));
        et.setBackgroundResource(R.drawable.bg_search);
        et.setPadding(dp(18), 0, dp(18), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(10);
        box.addView(et, lp);
        return et;
    }

    /** Añade o edita un equipo SMB. Con authFailed explica que hacen falta usuario y contraseña. */
    private void editSmbServer(Db.SmbServer existing, String host, boolean authFailed, final SmbCallback cb) {
        final Db.SmbServer cur = existing != null ? existing : new Db.SmbServer();
        if (existing == null && host != null && !host.isEmpty()) {
            Db.SmbServer saved = db.smbServerFor(host);
            if (saved != null) {
                cur.id = saved.id;
                cur.name = saved.name;
                cur.domain = saved.domain;
                cur.user = saved.user;
            }
            cur.host = host;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(4), dp(24), dp(4));
        if (authFailed) {
            TextView t = new TextView(this);
            t.setText("«" + host + "» pide usuario y contraseña. Usa los mismos con los que entras a ese equipo "
                    + "(en Windows: tu usuario o correo de Microsoft y su contraseña).");
            t.setTextColor(getColor(R.color.on_surface_variant));
            t.setTextSize(14);
            box.addView(t);
        }
        final int text = InputType.TYPE_CLASS_TEXT;
        final EditText eHost = field(box, "Equipo: nombre o IP (p. ej. 192.168.1.20)", cur.host,
                text | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText eUser = field(box, "Usuario", cur.guest ? "" : cur.user, text);
        final EditText ePass = field(box, "Contraseña", cur.guest ? "" : cur.pass,
                text | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText eDomain = field(box, "Dominio o grupo (opcional)", cur.domain, text);
        final EditText eName = field(box, "Nombre para mostrar (opcional)", cur.name, text
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        final android.widget.CheckBox guest = new android.widget.CheckBox(this);
        guest.setText("Entrar como invitado (sin contraseña)");
        guest.setTextColor(getColor(R.color.on_surface));
        guest.setButtonTintList(ColorStateList.valueOf(getColor(R.color.primary)));
        guest.setChecked(cur.guest && !authFailed && existing != null);
        guest.setOnCheckedChangeListener((b, on) -> {
            eUser.setEnabled(!on);
            ePass.setEnabled(!on);
            eDomain.setEnabled(!on);
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(8);
        box.addView(guest, glp);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(existing != null ? "Editar equipo" : authFailed ? "Iniciar sesión" : "Añadir equipo")
                .setView(sv)
                .setPositiveButton(authFailed ? "Entrar" : "Guardar", null)
                .setNegativeButton("Cancelar", null).create();
        dlg.setOnShowListener(di -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String h = eHost.getText().toString().trim().replaceFirst("^(smb:)?[/\\\\]+", "")
                    .replaceAll("[/\\\\].*$", "");
            if (h.isEmpty()) {
                eHost.setError("Escribe el nombre o la IP del equipo");
                return;
            }
            cur.host = h;
            cur.guest = guest.isChecked();
            cur.user = cur.guest ? "" : eUser.getText().toString().trim();
            cur.pass = cur.guest ? "" : ePass.getText().toString();
            cur.domain = cur.guest ? "" : eDomain.getText().toString().trim();
            String n = eName.getText().toString().trim();
            cur.name = n.isEmpty() ? h : n;
            if (!cur.guest && cur.user.isEmpty()) cur.guest = true;
            dlg.dismiss();
            io.execute(() -> {
                db.saveSmbServer(cur);
                main.post(() -> cb.onSaved(cur));
            });
        }));
        dlg.show();
    }

    private void addUpnpServer() {
        askText("Añadir servidor (IP o URL)", "", "p. ej. 192.168.1.20",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, input -> {
            toast("Buscando el servidor…");
            net.execute(() -> {
                List<Upnp.Server> found = Upnp.probe(input);
                main.post(() -> {
                    if (found.isEmpty()) {
                        new AlertDialog.Builder(this).setTitle("No se encontró el servidor")
                                .setMessage("Comprueba la IP y que el servidor DLNA/UPnP esté activo.\n\n"
                                        + "También puedes escribir la URL de su descripción, por ejemplo "
                                        + "http://192.168.1.20:8200/rootDesc.xml")
                                .setPositiveButton("Aceptar", null).show();
                        return;
                    }
                    for (Upnp.Server sv : found) io.execute(() -> db.addShortcut(sv.name, "upnp", sv.controlUrl, "0"));
                    toast(found.size() == 1 ? "Servidor añadido: " + found.get(0).name
                            : plural(found.size(), "servidor añadido", "servidores añadidos"));
                    main.postDelayed(() -> {
                        if (top().kind == K_UPNP) render(false);
                    }, 300);
                });
            });
        });
    }

    private static String friendlyError(Exception e) {
        String m = String.valueOf(e.getMessage());
        String l = m.toLowerCase(Locale.ROOT);
        if (e instanceof java.net.UnknownHostException || l.contains("unknown host") || l.contains("failed to connect")
                || l.contains("timed out") || l.contains("timeout"))
            return "No se pudo conectar con el equipo.\nComprueba que está encendido y en la misma Wi‑Fi.";
        if (l.contains("bad network name") || l.contains("not found") || l.contains("cannot find"))
            return "La carpeta ya no existe o el nombre del recurso compartido cambió.";
        return "No se pudo abrir.\n" + m;
    }

    private void confirm(String t, String msg, final Runnable yes) {
        new AlertDialog.Builder(this).setTitle(t).setMessage(msg)
                .setPositiveButton("Aceptar", (d, w) -> yes.run())
                .setNegativeButton("Cancelar", null).show();
    }

    private void clearSearch() {
        search.setText("");
        hideKeyboard();
    }

    private void clearSearchSilently() {
        query = "";
        if (search.getText().length() > 0) search.setText("");
        hideKeyboard();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private static String host(String url) {
        try {
            return Uri.parse(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    private String dateFmt(long ms) {
        return DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(ms));
    }

    private static String plural(int n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    private static String sanitize(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", "").trim();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void toastAsync(final String s) {
        main.post(() -> toast(s));
    }
}
