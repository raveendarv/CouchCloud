package io.freemytv;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.tv.TvInputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The home screen, styled after the Apple TV app with the macOS 27 glass:
 *  - at the top left, the "For You" title and the tabs (Explore, Movies, Shows); at the top right, icon-only glass
 *    buttons (Live TV, HDMI Inputs, Settings), with the focused one's name below it, and the small crypto quotes
 *    (logo + price) at the right end of the tab row;
 *  - three cards with the titles recommended for right now in the selected tab (Recs, from TMDB); the background is
 *    the first card's photo, heavily blurred and almost white (Backdrop); without picks, one of your own photos
 *    (Photos) the same way, or else a light gradient;
 *  - at the bottom, the glass shelf with the apps (icons in each brand's color, like the tvOS Dock; the focused one
 *    grows);
 *  - ↓ on the shelf: everything moves up and the bottom drawer appears (inputs, shortcuts, weather for the next hours
 *    and quotes with the 24 h change); the background lightens (darkens at night). ↑ or Back closes it;
 *  - from sunset to sunrise, a night look: dark background, smoked glass and white text.
 * Measurements are in a 1920×1080 space (k = width / 1920). The screen is split into layers so the TV's weak GPU only
 * redraws what changed.
 */
final class HomeView extends ViewGroup implements Choreographer.FrameCallback, HomeData.Listener, Recs.Listener {
    // tvOS grid (Human Interface Guidelines): content inside the safe area, 80 px from the sides and 60 from top and
    // bottom; 40 px between items; 7 columns of 217 px (the apps). The shelf glass extends 36 px past the tiles (the
    // same padding on all four sides) and the tile corners are concentric with it (glass radius = radius + padding).
    private static final float MARGIN = 80, CONTENT_R = 1840;
    // Hero, anchored at the bottom (a two-line title grows upward).
    private static final float HERO_TITLE_W = 900;
    // Shelf: tiles with corners concentric with the glass (glass radius = tile radius + padding).
    // Shelf like the tvOS 27 Dock: icons in each brand's color, 48 apart, and the glass bar hugging them with 40 of
    // padding (the focused icon grows 20% without touching its edge). The icons are 16:9, the shape of the apps' TV
    // banners, so those are never stretched: up to 224 × 126, 178 × 100 with eight apps, 133 × 75 with ten
    // (HomeApps.shelfVisible; past that the shelf scrolls).
    private static final float SHELF_PAD = 40, TILE_GAP = 48;
    private static final float TILE_RADIUS = 22;
    // Tile focus (Apple TV style): it grows from the center and its shadow drops (it "rises" toward the viewer).
    private static final float FOCUS_GROW = 0.2f;
    // Corner capsule.
    // Corner capsule: the height and top offset of the tvOS tab bar (68 and 46).
    private static final float CAPSULE_TOP = 46, CAPSULE_H = 68, BUTTON = 56;
    // Bottom drawer (measured with it open; everything moves up by SHIFT).
    private static final float SHIFT = 560, ROW_TITLE = 518, ROW_TOP = 540, ROW_H = 126, CARDS_TOP = 708, CARDS_H = 300;
    // "All Apps" sheet.
    private static final int COLUMNS = 5, VISIBLE_ROWS = 3;
    private static final float GRID_W = 300, GRID_H = 169, GRID_GAP = 40, GRID_ROW = 239, GRID_TOP = 196, GRID_RADIUS = 22;
    private static final int SMOKE = 0xFF111113, INK = 0xFF1C1C1E, WHITE = 0xFFF5F5F7;
    private static final int UP_COLOR = 0xFF30D158, DOWN_COLOR = 0xFFFF453A;
    private static final long TOAST_MS = 6000, FADE_MS = 800;
    private static final int FADE_STEPS = 5;
    private int fadeStep = -1;
    /** Blur radii of the shadow and shadowDeep paints (Shadows needs them to draw the same blur on older TVs). */
    private static final float SHADOW_BLUR = 26, DEEP_BLUR = 30;
    private static final int SKY = 0, HERO = 1, STATUS = 2, PLATTER = 3, TILES = 4, DRAWER = 5, SHEET = 6, TOAST = 7, WATCH = 8, INFO = 9, PANEL = 10, INFO_BG = 11, EPISODE_PANEL = 12;
    private static final int Z_STATUS = 0, Z_HERO = 1, Z_SHELF = 2, Z_DRAWER = 3;
    private static final ExecutorService LOADER = Ui.background(1);
    // Light design (the L_ constants): title, tab bar, three recommendation cards and the shelf.
    // The tab bar is a 68 px capsule; the cards sit on the 5-column grid (the wide one spans 3).
    private static final float L_TITLE_BASE = 122, L_TABBAR_TOP = 158, L_TABBAR_H = 68, L_CARDS_TOP = 273, L_CARD_H = 420;
    /** Card slots on screen (one wide, the others tall): a window over the tab's row, which grows as the focus nears its end. */
    private static final int VISIBLE = 3;
    private static final float L_TALL_W = 320, L_CARD_GAP = 40, L_BUTTON = 68, L_BUTTON_GAP = 20, L_BUTTON_CY = 103;
    private static final float L_PLATTER_TOP = 814, L_TILE_H = 126;
    private static final float L_DATE_BASE = 330, L_CLOCK_BASE = 540, L_WEATHER_BASE = 626, L_QUOTES_BASE = 694;
    private static final int L_INK = 0xFF1D1D1F, L_DIM = 0xFF6E6E73, L_FAINT = 0xFF8E8E93;
    private static String[] tabs;
    private static int tabsGeneration = -1;
    /** Slots for the tabs in topFocus/topRects (the round buttons come after): Tabs.MAX at most; tabList is what shows. */
    private static final int TABS = Tabs.MAX;
    private List<Tabs.Tab> tabList = Tabs.enabled();
    private int tabsVersion = Prefs.version;
    private boolean tabsJellyfin = JellyfinUser.on();
    private static final int Z_TOP = 4, Z_CARDS = 5;
    // Continue Watching (Watching): a row of 16:9 cards under the shelf, what you were watching in each app and where
    // you stopped. ↓ on the shelf lifts the whole screen by W_LIFT to show it (the top scrolls off, as a page does); ↓
    // again opens the drawer, and the row fades as the drawer comes up.
    private static final int Z_WATCH = 10;
    private static final float W_LIFT = 400, W_TITLE_BASE = 672, W_TOP = 712, W_W = 390, W_H = 219, W_GAP = 40, W_RADIUS = 20;
    private static final int W_VISIBLE = 4;
    private List<Watching.Entry> watchItems = new ArrayList<>();
    private Spring[] watchFocus = new Spring[0];
    private RectF[] watchRects = new RectF[0];
    private int watchIndex, watchFirst;
    private final Spring watchScroll = new Spring(0.34f, 1f, 0);   // the row's x offset while it scrolls to the focused card
    private final Spring peek = new Spring(0.46f, 0.92f, 0);
    private boolean peekOpen, watchDirty, peekWasMoving;
    private final Map<String, HomeApps.Item> watchTiles = new HashMap<>();   // an app's tile, for a card without a picture
    private final Map<String, LinearGradient> watchGradients = new HashMap<>();   // a card's brand gradient, one per app
    private final Watching watching;
    private final SeriesWatch series;   // new episodes, and how far you got in each
    private Paint wTitle, wMeta;
    private LinearGradient wScrim;   // unit gradient under a card's progress bar, placed with shaderMatrix
    private static final String REMOVE_WATCH = "remove-watch";
    private static final int WATCH_MENU = 6;   // menuPills: a Continue Watching card's hold menu (one pill: remove)
    private static final int POWER_MENU = 7;   // menuPills: Turn off's choices, big round buttons in the middle of the screen
    private static final int DL_LIST = 11;   // menuPills: the list under one of the download picker's chips (languages, sites, the order)
    private static final int SEARCH_LANG = 9, SEARCH_GENRE = 10;   // menuPills: the Search page's drop-downs, one pill per row under their pill
    private static final float P_BUTTON = 132, P_GAP = 280;   // centers ~410 px apart: the longest hint fits between them
    private Watching.Entry menuEntry;
    // Search page (the remote's Assistant button, or the magnifier left of the tabs), on the sheet layer: a glass
    // field and a mic button at the top, the results as cards in the All Apps grid below.
    private static final int SEARCH_SLOT = TABS + HomeApps.MAX_TOP;   // the magnifier's slot in topFocus/topRects
    private static int tabsChoices = -1;   // the selected tab's name carries its window or language: made again when they change (Recs.choices)
    private static final int S_FIELD = 0, S_MIC = 1, S_RESULTS = 2, S_CLEAR = 3, S_KIND = 4, S_LANG = 5, S_RECENT = 6, S_GENRE = 7;   // Clear: right of the mic, while there is something to clear; KIND, LANG: the filters, between the field and the mic
    // The field and the mic span the grid's width, so the drop-downs and the count line up with it.
    private static final float S_FIELD_W = 1580, S_PILL_H = 60, S_FIELD_TOP = 104, S_FIELD_H = 80, S_GRID_TOP = 360;
    /** Results: 6 posters (2:3) of 250 × 375 a row, the title and a second line under each, left aligned like the home
     *  cards; one row fits whole and the next shows its top, the rest scroll. A name too long runs past (drawName). */
    private static final float S_W = 250, S_H = 375, S_GAP = 36, S_ROW = 505, S_RADIUS = 20;
    private static final int S_COLS = 6;

    private final Activity activity;
    private final Scene scene = new Scene();
    private final HomeData data;
    private final Recs recs;
    private final Click click;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences ui;
    private final TvInputManager tvInputs;
    private final Spoken spoken = new Spoken(this, new Spoken.Source() {
        @Override public void items(List<Integer> out) { a11yItems(out); }
        @Override public String text(int id) { return a11yText(id); }
        @Override public boolean bounds(int id, Rect out) { return a11yBounds(id, out); }
        @Override public int focused() { return a11yFocused(); }
        @Override public void focus(int id) { a11yFocus(id); }
        @Override public void click(int id) {
            if (dlOpen) {
                int group = (id - 1) / 1000, i = (id - 1) % 1000;
                if (group == DOWNLOAD_ROWS && i < dlItems.size() && !dlSending) {
                    if (dlIndex != i) a11yFocus(id);
                    dlSend();
                }
            } else if (infoOpen && epOpen) episodeAct();
            else if (infoOpen && epIn) epListAct();
            else if (infoOpen) infoAct();
            else activate();
        }
        @Override public boolean clickable(int id) { return (id - 1) / 1000 != WIDGETS; }
        @Override public boolean holdable(int id) {
            int group = (id - 1) / 1000, i = (id - 1) % 1000;
            return (group == GRID && canToggleShelf(i)) || (group == SEARCH && i >= 3 && searchOpen && i - 3 < results.size() && results.get(i - 3).detailed)
                    || (group == Z_WATCH && !covered() && i < watchItems.size());
        }
        @Override public void hold(int id) { a11yHold(); }
    });
    private final RectF a11yRect = new RectF();
    private final Layer sky, heroLayer, status, platter, tiles, drawerLayer, sheetLayer, infoBgLayer, infoLayer, epLayer, panelLayer, toastLayer, watchLayer;
    private final boolean homeLayers;
    private int zone = Z_SHELF;

    // Night look (like Apple's "Automatic" appearance): darker from sunset to sunrise, with a 2 s transition.
    private static final long NIGHT_MS = 2000;
    private boolean nightTarget;
    private float night, nightFrom;     // 0 = day, 1 = night
    private long nightAt;
    private final int[] glassNight = new int[Backdrop.GW * Backdrop.GH], frostNight = new int[Backdrop.FW * Backdrop.FH];
    private final int[] neutralGlassPx = new int[Backdrop.GW * Backdrop.GH], neutralFrostPx = new int[Backdrop.FW * Backdrop.FH];
    private boolean nightPair;          // the glass holds both photos (day and night), blended by `night`
    private Shader nightGradient;

    // At the top: tabs (0 to 2) and icon-only buttons (3 to 5); the three cards
    private int tab, topIndex, cardIndex;
    /** The pick in the first slot (the window's start) and the pick whose backdrop is the background. */
    private int cardStart, featuredCard = -1;
    /** You were on a card of this row and left it (cardHeld), or on an app of your choice (appHeld): going back lands on it, not on the nearest one. */
    private boolean cardHeld, appHeld;
    private int widgetIndex;    // with TalkBack on, the drawer's weather (0) or quotes (1) card can take the focus
    private List<Recs.Pick> cards = new ArrayList<>();
    // The tabs (TABS slots), then the round buttons at the top right (up to HomeApps.MAX_TOP).
    private final Spring[] topFocus = new Spring[TABS + HomeApps.MAX_TOP + 1];   // + the magnifier (SEARCH_SLOT)
    private final RectF[] topRects = new RectF[TABS + HomeApps.MAX_TOP + 1];
    private final Spring[] cardFocus = new Spring[VISIBLE];
    /** Accordion: 1 for the wide card, 0 for the tall ones; the featured card is the focused one (or the last focused). */
    private final Spring[] cardWide = new Spring[VISIBLE];
    /** Each slot's share of the wide card as laid out (0 to 1): the picture and the text follow the card's real shape. */
    private final float[] cardShare = new float[VISIBLE];
    /** The row slides when the window over the picks moves on (±1 → 0); slidePick: the pick that leaves. */
    private final Spring slide = new Spring(0.36f, 0.9f, 0);
    private int slidePick = -1;
    private final RectF slideRect = new RectF(), slideA = new RectF(), slideB = new RectF();
    // The card's menu (hold OK on a pick): a row of round buttons under the card, in the home screen's own style.
    private boolean menuOpen, menuOkDown;
    /** RATINGS: Watched under a card; FILTER: the list of a row of the filter panel. */
    private static final int NO_PILLS = 0, FILTER = 1, RATINGS = 4;
    private static final String[] RATING_ACTIONS = {"rate:4", "rate:6", "rate:8", "rate:10"};
    private static final String UNWATCH = "unwatch";
    private int menuPills;
    private String menuFilter = "";   // the filter panel's row whose list is open
    private Recs.Pick menuPick;
    private String menuVerdict;   // the verdict already given for menuPick, lit in the row
    private final RectF menuCard = new RectF();
    private final RectF menuPanel = new RectF();   // a drop-down: the panel its rows sit in
    private final Path menuClip = new Path();   // the card (or tab pill) left bright: a rounded hole in the dim
    private final List<String> menuActions = new ArrayList<>();
    private int menuIndex;
    private final Spring menu = new Spring(0.3f, 0.85f, 0);
    private static final int MENU_MAX = 5 + Languages.MAX, INFO_MAX = 10;   // a drop-down: all languages and each; Info: tiles and pills
    private final Spring[] menuFocus = new Spring[MENU_MAX];
    private final RectF[] menuRects = new RectF[MENU_MAX];
    private final String[] menuLabels = new String[MENU_MAX];
    private final boolean[] menuChecked = new boolean[MENU_MAX];   // a drop-down's chosen entries
    private int featured;
    private final RectF[] cardRects = new RectF[VISIBLE];
    // Info page (hold OK on a title → Info): the title in full, over everything but the panels and toasts, in its own layer.
    private static final float I_COLUMN = 980, I_ROW_CY = 890;
    private static final int I_LINES = 3, I_LINES_MORE = 8;   // the synopsis: folded (… More), then in full (it still ends above the pills)
    private Bitmap infoPhoto;   // the title's photo, full screen (decoded when the page opens, dropped once it closes)
    private long infoPhotoAt;   // when it came: it fades in (the card's picture, cropped otherwise, made it jump)
    private boolean infoPhotoComing;
    private boolean infoStreamPending;   // Stremio's tile stands in, dimmed and shimmering, until its add-ons answer
    private long infoPhotoWaitSince;   // a search result's photo is downloading (0: not waiting): a skeleton stands in
    private static final long PHOTO_FADE_MS = 280;
    private final Path brandPath = new Path();
    private LinearGradient infoScrimLeft, infoScrimBottom;   // the photo fades into black behind the words and the row
    private StaticLayout infoOverviewFull;
    private boolean infoTruncated, infoExpanded, infoOnMore;
    // The director's and the cast's names take the focus (Up from the pills): OK searches that person's titles.
    private static final int NAMES_MAX = 12;
    private final String[] nameText = new String[NAMES_MAX];
    private final float[] nameX1 = new float[NAMES_MAX], nameX2 = new float[NAMES_MAX];
    private final int[] nameLine = new int[NAMES_MAX], nameRow = new int[NAMES_MAX];   // its line on the page (the director's first), and in its own layout
    private final boolean[] nameCast = new boolean[NAMES_MAX];
    private final Spring[] nameFocus = new Spring[NAMES_MAX];
    private int nameCount, infoName = -1;   // -1: the focus isn't on a name
    /** Where a name's search was started: the page, the pages behind it, the name, and what Search had typed (null: it wasn't open). */
    private static final class NameBack {
        final Recs.Pick pick;
        final boolean inRow;
        final List<InfoBack> pages;
        final int name;
        final String query;
        NameBack(Recs.Pick pick, boolean inRow, List<InfoBack> pages, int name, String query) { this.pick = pick; this.inRow = inRow; this.pages = pages; this.name = name; this.query = query; }
    }
    private final List<NameBack> nameBack = new ArrayList<>();   // Back in Search returns to the last one, on its name
    private float infoMoreY;   // where "More" sits, after the folded synopsis's last line
    private final Spring infoMore = new Spring(0.26f, 0.85f, 0);
    private boolean infoOpen;
    private Recs.Pick infoPick;
    private int infoIndex;
    private final List<String> infoActions = new ArrayList<>();   // INFO page row: TRAILER, the services' keys, the verdicts
    private final List<HomeApps.Item> infoItems = new ArrayList<>();   // the services' tiles, one per action (null for a round button)
    private final Spring info = new Spring(0.3f, 0.85f, 0);
    private final Spring[] infoFocus = new Spring[INFO_MAX];
    private final RectF[] infoRects = new RectF[INFO_MAX];
    private StaticLayout infoTitle, infoOverview;
    private String infoMeta = "", infoDirLabel = "", infoCastLabel = "";   // already cut to the column (nothing is built per frame)
    private StaticLayout infoDirector, infoCast;   // the names, white, the dots between them dim; null: none
    private float infoCredCol;   // where the names start, after the widest label
    // The ratings by logo (0 TMDB, 1 IMDb, 2 Rotten Tomatoes; drawn in RATING_ORDER): the number, a dim note ("40K"); "" = none.
    private final String[] infoPills = new String[3], infoPillNotes = new String[3], infoLabels = new String[INFO_MAX];
    private LinearGradient tmdbLogo;   // TMDB's green to blue, over the logo's width
    private int infoMetaPlain;   // infoMeta up to here is plain; the rest (why this pick) is drawn in colour
    private static final int WHY_COLOR = 0xFFC4A8FF;
    private TextPaint iTitle, iBody;
    private Paint iMeta, iLabel, iPill, iChip, iTile, iPillNote, iLogo, iCredLabel;
    private TextPaint iCredName;
    // Under the tiles: the film's collection (row 0) and more like it (row 1), as posters. Down from the last row slides the page up to them.
    private static final int REL_MAX = Related.MAX;
    private static final float I_HINT_BASE = 1036, I_SCROLL = 864, R_TOP = 1140, R_STEP = 440, R_W = 172, R_H = 258, R_GAP = 28;   // posters (2:3): both rows and their two lines of text fit the screen
    private Recs.InfoRows infoRel;   // null until they are in
    private final List<Recs.Pick>[] relPicks = newRows();   // the rows as shown (empty: no row)
    private final String[][] relTitles = new String[2][REL_MAX], relSubs = new String[2][REL_MAX], relTags = new String[2][REL_MAX];
    private String relHint = "", relCollection = "", relCrumb = "";
    private final String[] relHead = new String[2];
    private final float[] relHeadW = new float[2];
    private int relRow = -1;   // -1: the focus is above (the pills and tiles)
    private final int[] relIndex = new int[2];
    private final Spring infoScroll = new Spring(0.42f, 1f, 0), relIn = new Spring(0.3f, 1f, 0);   // slid up; the rows (and the hint) fade in when they come
    private final Spring[][] relFocus = new Spring[2][REL_MAX];
    private final Spring[] relSlide = {new Spring(0.36f, 0.9f, 0), new Spring(0.36f, 0.9f, 0)};   // how many cards each row has moved over
    private Recs.Pick relOpening;   // OK on a card: its details are loading (the loading light over it)
    private boolean relShimmer;     // a card's picture is still coming: frames until it does
    private boolean relRunning, sRunning;   // the focused card's long name is running past (the Info page's rows, Search): frames while it does
    private String runText;         // that name, its width and when it took the focus
    private float runWidth;
    private long runSince;
    private final RectF relCell = new RectF(), liftRect = new RectF();
    /** Back on a page reached from those rows: the page before, with the card it was left from. */
    private static final class InfoBack {
        final Recs.Pick pick;
        final int row, index;
        final boolean inRow;
        InfoBack(Recs.Pick pick, int row, int index, boolean inRow) { this.pick = pick; this.row = row; this.index = index; this.inRow = inRow; }
    }
    private final List<InfoBack> infoBack = new ArrayList<>();
    // A series: its episodes are a list of their own over the page (the seasons on the left, a row per episode), and the
    // focused episode's panel from the right (its picture, what happens in it, play it, mark it watched).
    private static final String EPISODE = "episode", EPISODES = "episodes";   // the first action pills: on to your next episode; the list of them all
    private static final String E_STREMIO = "stremio", E_APP = "app", E_MARK = "mark", E_UPTO = "upto", E_REMIND = "remind";
    private static final float E_W = 320, E_H = 180, EP_W = 760, EL_X = 500, EL_TOP = 236, EL_STEP = 216, EL_ROWS = 4, ES_STEP = 84, ES_H = 74;   // the list: rows right of the seasons' column
    private boolean epOn, epIn, epOnChip, epOpen, epNone;   // a series' page; the list is open; the focus is on its seasons; the panel is open; the season has no episodes
    private int epSeasonAt;   // the season under the focus (the one shown is epSeason)
    private StaticLayout[] epOver = new StaticLayout[0];
    private String[] epSeasonNames = new String[0], epSeasonNotes = new String[0];   // "Season 2", "10 episodes · 2015"
    private final Spring epView = new Spring(0.3f, 1f, 0);
    private List<Recs.Episode> eps = new ArrayList<>();
    private List<Recs.Season> epSeasons = new ArrayList<>();
    private int epWant;   // a notice's episode (season × 10000 + episode) to open once its season is in; 0: none
    private int epSeason = -1, epIndex, epNext = -1, epAct;   // epSeason: into epSeasons, -1 until they are in; epNext: the first you haven't watched
    private String[] epNames = new String[0], epFull = new String[0], epSubs = new String[0];
    private boolean[] epSeen = new boolean[0];
    private float[] epPart = new float[0];   // how far you got in each, 0 to 1 (0: not known, or not begun)
    private Spring[] epFocus = new Spring[0];
    private final Spring epSlide = new Spring(0.36f, 0.9f, 0), epChip = new Spring(0.26f, 0.85f, 0), epPan = new Spring(0.3f, 0.85f, 0);
    private final Spring[] epActFocus = new Spring[4];
    private final List<String> epActions = new ArrayList<>(), epLabels = new ArrayList<>(), epNotes = new ArrayList<>();
    private String epHead = "", epHeadNote = "", epChipText = "", epPill = "", epNextTag = "", epKicker = "", epTitle = "", epMeta = "", infoNote = "";
    private float epBtnTop, infoBgSlide;
    private String epApp, epLink;   // the panel's service button: the service, and the episode's own link there (null: the series' page)
    private static final float E_BTN = 56, E_BTN_STEP = 66;
    private StaticLayout epBody;
    private TextPaint ePanBody;
    private static final int INFO_BACK_MAX = 10;
    private boolean infoInRow;   // the page's title is one of the home rows' (Not interested takes it out of them)
    private Paint rHead, rHeadNote, rSub, rTag;
    private TextPaint rCrumb, rTitle;

    @SuppressWarnings("unchecked")
    private static List<Recs.Pick>[] newRows() {
        return new List[] {new ArrayList<Recs.Pick>(), new ArrayList<Recs.Pick>()};
    }
    // Download picker (the Download pill on a movie's Info page): Radarr's releases over the dimmed page, OK sends one.
    private static final ExecutorService DOWNLOADS = Ui.background(3);
    private static final int D_LOADING = 0, D_LIST = 1, D_EMPTY = 2, D_FAILED = 3, DOWNLOAD_ROWS = 11;
    private static final float D_TOP = 280, D_STEP = 146, D_ROW_H = 140, D_LEFT = 250, D_W = 1420, D_PAD = 28, D_TEXT_W = 1090;
    // The chips over the list, only what this film's list has: "res:1080p" for each resolution, then these, then Clear (CLEAR_FILTERS).
    private static final String D_CAM = "cam", D_LANG = "lang", D_SITE = "site", D_SORT = "sort";
    private static final int D_CHIPS = 12;   // room for them: Releases knows four resolutions
    /** One release as drawn: its texts and where they sit, made once when the list arrives. */
    private static final class DlRow {
        Releases.Row row;
        String[] chips;
        float[] chipX, chipW;
        boolean resolution, best;   // the first chip is the resolution (drawn filled); Radarr's own first choice
        String title = "", name = "", warn = "", line = "", seed = "";   // name: the torrent's, on a line of its own
        float bestX, warnW, sizeX, seedX;
        int seedColor;   // 0: no count (usenet)
    }
    private final Spring dl = new Spring(0.3f, 0.85f, 0);
    private final Spring dlFocus = new Spring(0.26f, 0.85f, 0);    // the focused row as a float: the white highlight slides
    private final Spring dlScroll = new Spring(0.34f, 1f, 0);      // the first row shown
    private final RectF dlPanel = new RectF();
    private boolean dlOpen, dlOkDown, dlAsked, dlSending, dlHasFile;
    private int dlSession, dlState, dlIndex, dlFailState;
    private int dlMovie, dlYear, dlSort, dlFilterIndex;   // the movie's TMDB id and year; the order; the focused filter chip
    private String dlTitle, dlRes = "", dlSite = "", dlLang = "", dlBestText = "", dlButton = "";   // dlRes, dlSite, dlLang: what was chosen, on any film (several, comma separated)
    private String dlResOn = "", dlSiteOn = "", dlLangOn = "";   // of those, what this film's list has: the filter at work
    private List<String> dlResAll = new ArrayList<>(), dlSiteAll = new ArrayList<>(), dlLangAll = new ArrayList<>();   // what this list offers
    private boolean dlNoCam, dlHasCam;   // cinema recordings hidden; the list has some
    private final List<String> dlChips = new ArrayList<>();
    private String dlOriginal = "";   // the film's original language as Radarr names it ("Japanese"), or "" when unknown
    private boolean dlOnFilter;
    private Downloads.Item dlReplace;   // "Pick another release": the download the choice takes the place of
    private Releases.Row dlBest;
    private StaticLayout dlHelp;        // what to do next, under an empty or failed search
    private float dlSortX, dlBestW;
    private final RectF[] dlFilterRects = new RectF[D_CHIPS];
    private final String[] dlFilterLabels = new String[D_CHIPS], dlFilterCounts = new String[D_CHIPS];   // a resolution's chip says how many releases it would show
    private final float[] dlFilterCountX = new float[D_CHIPS];
    private final boolean[] dlFilterLit = new boolean[D_CHIPS];
    private final Spring dlFilter = new Spring(0.22f, 0.9f, 0);   // 1: the focus is on the filter chips
    private TextPaint dSub;
    private Radarr.Cancel dlSearch;
    private List<Releases.Row> dlRows = new ArrayList<>();
    private List<DlRow> dlItems = new ArrayList<>();
    private String dlHeader = "", dlStatus = "", dlMessage = "", dlFailMessage = "", dlSendText = "";
    // Downloads: Radarr's queue. A ring on a top button while something is on its way, and a panel from the right.
    private static final int[] Q_COLORS = {0xFF30D158, 0xFFB8B8BE, 0xFFFF9F0A, 0xFFB8B8BE, 0xFF64D2FF, 0xFFFF453A};   // by Downloads' states
    private static final float Q_LEFT = 1020, Q_PAD = 56, Q_TOP = 196, Q_ROW_H = 172, Q_STEP = 186, Q_IN = 26, Q_PILL = 68, Q_PILL_STEP = 80;
    private static final long Q_SLOW_MS = 29_000, Q_FAST_MS = 3000;   // the home screen's tick is 15 s: every other one
    private static final String Q_PAUSE = "pause", Q_RESUME = "resume", Q_FORCE = "force", Q_REMOVE = "remove", Q_ANOTHER = "another",
            Q_CANCEL = "cancel", Q_KEEP = "keep", Q_DELETE = "delete";
    /** One download as drawn: its texts, made when the queue arrives. */
    private static final class QRow {
        Downloads.Item it;
        String title, state, release, facts;   // release: the torrent's name, as Radarr has it
        float stateX;
        int color;
    }
    private List<Downloads.Item> queue = new ArrayList<>();   // replaced whole by each answer, never changed in place by a thread
    private List<Downloads.Item> qSeen = new ArrayList<>();   // the last queue Radarr gave, kept in home-ui: what left it while the TV or the server was off
    private List<QRow> qRows = new ArrayList<>();
    private final java.util.HashSet<Integer> qRemoved = new java.util.HashSet<>();   // taken out here: Radarr may list them a moment longer
    private final Spring q = new Spring(0.3f, 0.85f, 0), qFocus = new Spring(0.26f, 0.85f, 0), qScroll = new Spring(0.34f, 1f, 0);
    private final Spring qMenu = new Spring(0.26f, 0.9f, 0), qMenuFocus = new Spring(0.22f, 0.85f, 0);
    private final RectF qPanel = new RectF(), qMenuRect = new RectF();
    private boolean panelApart;   // one panel (releases, Downloads, the bell) is open alone: its dim and glass are in panelLayer
    private boolean qBusy, qOpen, qOkDown, qMenuOpen, qConfirm, qImporting;
    private Downloads.Item infoQ;   // the Info page's movie in the queue, or null
    private long qExpect;           // a release was just sent: the queue is asked often until it shows (or this passes)
    private int qSession, qIndex, qOverall = -1, qFail, qMenuIndex;
    private long qAt;
    private String qSummary = "", qCount = "", qFailMessage = "", qMenuTitle = "", qMenuSub = "";
    private Downloads.Item qMenuItem;
    private final List<String> qActions = new ArrayList<>(), qLabels = new ArrayList<>(), qSymbols = new ArrayList<>();
    {
        for (int i = 0; i < dlFilterRects.length; i++) dlFilterRects[i] = new RectF();
    }
    // Notifications (the bell): a movie downloaded, a reminded title out, a series' new episodes. OK opens the title, Right is its Clear, Up is Clear all
    private static final float N_TOP = 196, N_ROW_H = 112, N_STEP = 126;
    private List<Inbox.Note> inbox = new ArrayList<>();   // newest first, kept in home-ui
    private final Spring n = new Spring(0.3f, 0.85f, 0), nFocus = new Spring(0.26f, 0.85f, 0), nScroll = new Spring(0.34f, 1f, 0);
    private final Spring nClear = new Spring(0.24f, 0.8f, 0);   // the focus on a row's Clear: its button opens into a red pill
    private static final int N_GOT = 0xFF30D158, N_OUT = 0xFFFF9F0A, N_RED = 0xFFFF453A;
    private boolean nOpen, nOkDown, nOnClear, nOnAll;
    private int nIndex;
    private String nSummary = "", nCount = "", nClearAll = "", nClearOne = "";
    private String[] nTitles = new String[0], nLines = new String[0];
    private final RectF nAllRect = new RectF();
    private final Runnable qPoll = new Runnable() {
        @Override public void run() {
            pollQueue();
        }
    };
    private float dlMessageX, dlSendX;
    private TextPaint dName;
    private Paint dTitle, dMeta;
    // Search page
    private boolean searchOpen, sheetIsSearch, searchDirty, editing, jumpToResults;
    private int sZone = S_FIELD, sIndex;
    private List<Recs.Pick> results = new ArrayList<>();
    private Spring[] resultFocus = new Spring[0];
    private final Spring fieldFocus = new Spring(0.3f, 0.82f, 0), micFocus = new Spring(0.3f, 0.82f, 0), clearFocus = new Spring(0.3f, 0.82f, 0),
            kindFocus = new Spring(0.3f, 0.82f, 0), langFocus = new Spring(0.3f, 0.82f, 0), genreFocus = new Spring(0.3f, 0.82f, 0);
    /** The Search page's recent searches (pills while the field is empty), their places and focus. */
    private List<String> recents = new ArrayList<>();
    private final RectF[] recentRects = new RectF[6];
    private final Spring[] recentFocus = new Spring[6];
    {
        for (int i = 0; i < recentRects.length; i++) {
            recentRects[i] = new RectF();
            recentFocus[i] = new Spring(0.3f, 0.82f, 0);
        }
    }
    private final Spring sScroll = new Spring(0.34f, 1f, 0);
    /** 1 while the focus is among the results (they show in full), 0.65 while it is on the field or the mic (they wait, dimmer). */
    private final Spring resultsLit = new Spring(0.3f, 0.9f, 0.65f);
    private final RectF fieldRect = new RectF(), micRect = new RectF(), clearRect = new RectF(), kindRect = new RectF(), langRect = new RectF(), genreRect = new RectF(), resultCell = new RectF();
    private Field field;   // what the TV's keyboard types into (never visible: the field is drawn by hand)
    private String[] resultLabels, resultMetas;
    private Paint sQuery, sHint, sPill;
    private TextPaint sMeta, sTitle;
    private final Runnable runSearch = new Runnable() {
        @Override public void run() { recs.search(field.getText().toString(), true); }
    };
    private final Matrix shaderMatrix = new Matrix();
    private final List<HomeApps.Item> lightButtons = new ArrayList<>();
    private Paint lTitle, lTab, lTabOn, lCardTitle, lCardMeta, lQuote, lTip, lDate, lClock, lWeather, lClockQuote;
    private Paint lScore, scorePill;   // TMDB's user score on the cards: white on a dark pill
    private Shader lightGradient;

    // Shelf
    private List<HomeApps.Item> shelf = new ArrayList<>();
    private Spring[] tileFocus = new Spring[0];
    private RectF[] tileRects = new RectF[0];
    private final Map<String, Bitmap> crispLogos = new HashMap<>();   // logos already sized for the focused tile
    /** Each app's tile like its Apple TV icon: brand colors (top, bottom) and logo (0 = as is, 1 = white, 2 = dark). */
    private static final Map<String, int[]> TILE_STYLE = new HashMap<>();
    static {
        TILE_STYLE.put("netflix", new int[] {0xFF0A0A0A, 0xFF000000, 0});
        TILE_STYLE.put("youtube", new int[] {0xFF1C1C1E, 0xFF09090A, 0});
        TILE_STYLE.put("globoplay", new int[] {0xFFFF8A1F, 0xFFFF2D5A, 1});
        TILE_STYLE.put("prime", new int[] {0xFF2AA8FF, 0xFF0A68D4, 1});
        TILE_STYLE.put("disney", new int[] {0xFF173584, 0xFF08143F, 0});
        TILE_STYLE.put("max", new int[] {0xFF5C30E8, 0xFF221684, 0});
        TILE_STYLE.put("appletv", new int[] {0xFF1C1C1E, 0xFF000000, 0});
    }
    private final android.graphics.PorterDuffColorFilter whiteLogo =
            new android.graphics.PorterDuffColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);
    private final RectF platterRect = new RectF();
    private int shelfIndex;
    /** The first app the shelf shows: with more apps than fit, it scrolls with the focus. */
    private int shelfFirst;
    private final int shelfVisible;

    // Moving apps on the shelf (as on Apple TV): hold OK on a tile, then ← → move it, OK drops it, Back cancels. The
    // lifted tile wiggles; the others slide to their new places (each slot's x offset is a spring that returns to 0).
    private static final long HOLD_MS = 500, WIGGLE_MS = 300;
    private static final float LIFT_GROW = 0.08f, WIGGLE_DEG = 1.5f;
    private boolean reordering, reorderAnim, okHeld, holdArmed;
    private int liftIndex = -1;
    private long reorderAt;
    private float wiggle;
    private Spring[] tileSlide = new Spring[0];
    private final Spring moveLift = new Spring(0.3f, 0.72f, 0);
    private List<HomeApps.Item> reorderOrigin;
    private final Runnable holdStart = () -> { if (this.okDown && this.holdArmed) hold(); };

    // Corner capsule
    private List<HomeApps.Item> statusItems = new ArrayList<>();
    private Spring[] statusFocus = new Spring[0];
    private RectF[] statusRects = new RectF[0];
    private final RectF capsuleRect = new RectF();
    private float capsuleInfoW;
    private int statusIndex;

    // Hero and background
    private List<Recs.Pick> picks = new ArrayList<>();
    private int pickIndex, heroSlide = 1;
    private Hero hero, heroFrom;
    private long heroFadeAt, bgFadeAt;
    private final Spring heroFocus = new Spring(0.28f, 0.85f, 0);
    private Backdrop bgFrom, bgTo;     // null = gradient (no photo)
    private final int[] frostMix = new int[Backdrop.FW * Backdrop.FH];

    // Bottom drawer
    private List<HomeApps.Item> drawerItems = new ArrayList<>();
    private int drawerInputs;          // how many leading items are inputs (the rest are shortcuts)
    private Spring[] drawerFocus = new Spring[0];
    private RectF[] drawerRects = new RectF[0];
    private final RectF weatherCard = new RectF(), quotesCard = new RectF();
    /** The drawer's weather card: off, the weather now sits after the title with the time (the quotes take its room). */
    private static final boolean DRAWER_WEATHER = false;
    private final Spring drawer = new Spring(0.46f, 0.92f, 0);
    private boolean drawerOpen;
    private int drawerIndex;

    // "All Apps" sheet
    private List<HomeApps.Item> others = new ArrayList<>();
    private Spring[] gridFocus = new Spring[0];
    private String[] gridLabels;
    private final Spring sheet = new Spring(0.38f, 0.9f, 0);
    private final Spring scroll = new Spring(0.34f, 1f, 0);
    private final RectF focusedCell = new RectF();
    private boolean sheetOpen, shelfEdited;
    private int gridIndex;
    private long toggledAt;

    // Toasts
    /** A notice's kind: its icon and color (done: green check, info: blue, power: yellow, problem: red). */
    static final int NOTE_DONE = 0, NOTE_INFO = 1, NOTE_POWER = 2, NOTE_ERROR = 3;
    private static final String[] NOTE_SYMBOL = {"check", "bell", "power", "bell"};   // as the chosen prototype: a bell for info and problems
    private static final int[] NOTE_COLOR = {0xFF30D158, 0xFF0A84FF, 0xFFFFD60A, 0xFFFF453A};
    private final ArrayDeque<Object[]> toasts = new ArrayDeque<>();   // {text, kind}
    private StaticLayout toast, toastLine;   // the pill's text; the clock line's (it takes the line's place)
    private int toastKind;
    private String toastText;
    private boolean toastOnLine;   // where the notice on screen was last drawn: the clock line, or the pill
    private String toastSymbol;   // the notice's own icon (the broom for Free up memory), else its kind's
    private TextPaint noteLine;
    private long toastAt;

    // Frames
    private boolean running, tilesDirty, statusDirty, heroDirty, drawerDirty, gridDirty, motionDirty = true;
    private boolean homeUnder, infoFaded;   // the Info page covers the home screen; it was fading on the last frame
    private static final int BG_STEPS = 6;
    private View[] underInfo = new View[0];
    private boolean drawerWasMoving, idle;
    private long lastNanos, resumedAt, lastStep;
    private int slowFrames, slowWhat, movingFrames;
    private int drewLayers;         // the layers redrawn since the last frame callback (a bit per Layer kind), for the meter
    private long drewAt;
    private final FrameMeter meter = new FrameMeter("sky", "cards", "top", "platter", "shelf", "drawer", "sheet", "toast", "watching", "info", "panel", "infobg", "episode");   // frames that came late while something moved, and what moved (logged when the screen rests)
    private long worstFrame;
    private static final long BURST_MS = 1500;
    private int w, h;
    private float k = 1;
    private String clockText = "", dateText = "", weatherLine = "";
    private long weatherLineAt = -1;
    private int weatherLinePrefs = -1;
    private String weatherLineLanguage = "";
    private long clockMinute = -1;
    private boolean okDown, backDown;

    private Paint labelPaint, metaPaint, clockPaint, buttonPaint, capsuleText, tipPaint, quotePaint, staleQuote;
    private Paint rowTitle, drawerLabel, cardTitle, cardText, cardDim, cardDimRight, bigTemp, hourPaint, hourTemp;
    private Paint pricePaint, changePaint, sheetTitle;
    private TextPaint titlePaint, gridLabel, toastPaint;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowSoft = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowDeep = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shadows shadows = new Shadows();
    private final Paint imageFill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint veil = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tileFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF(), cell = new RectF(), screen = new RectF();
    private final TextPaint fitPaint = new TextPaint();
    private final RectF gridCell = new RectF();
    private LinearGradient[] tileShaders = new LinearGradient[0];
    private LinearGradient tileGlow, cardSheen;
    private float tileShaderH, cardSheenH;
    private LinearGradient lightSheen, lightRim;   // unit-square gradients, placed with shaderMatrix (cards change width)
    private android.graphics.ColorFilter veilFilter;
    private float veilAmount = -1;
    private int veilColor;
    private HomeData.Weather textWeather;
    private long textPricesAt = -1, textMinute = -1;
    private int textPrefs = -1;
    private String textLanguage;
    private String weatherTitle, nowTemp, highLow, sunriseText, sunsetText, staleText;
    private final String[] hourText = new String[6], hourTempText = new String[6];
    private final String[] priceText = new String[HomeData.COINS.length], changeText = new String[HomeData.COINS.length];

    /** What the hero shows: a recommendation or, without any, the date, the time and the weather. */
    private static final class Hero {
        String label = "", title = "", meta = "";
        boolean clock, button;
        int dots, dot;
        StaticLayout titleLayout;

        boolean sameText(Hero o) {
            return o != null && clock == o.clock && label.equals(o.label) && title.equals(o.title) && meta.equals(o.meta);
        }
    }

    /** One layer of the screen. It draws in full-screen coordinates: the glass needs each pixel's real position. */
    private final class Layer extends View {
        private final int kind;

        Layer(Context c, int kind) {
            super(c);
            this.kind = kind;
        }

        @Override protected void onDraw(Canvas c) {
            if (labelPaint == null) return;
            drewLayers |= 1 << kind;
            c.translate(-getLeft(), -getTop());
            // The layer may be shifted (bottom drawer): the glass reads the background from where it really is. The
            // drawer and the top buttons are always drawn as if resting in place (they are only visible there and are
            // not redrawn while they move).
            scene.setOffset(0, kind == DRAWER || kind == STATUS ? 0 : getTranslationY());
            shadows.dither = dark() > 0.5f;
            switch (kind) {
                case SKY: drawSky(c); break;
                case HERO: drawLightTop(c); break;
                case STATUS: drawLightButtons(c); break;
                case PLATTER: drawPlatter(c); break;
                case TILES: drawTiles(c); break;
                case DRAWER: drawDrawer(c); break;
                case WATCH: drawWatch(c); break;
                case SHEET: if (sheetIsSearch) drawSearch(c); else drawSheet(c); break;
                case INFO: drawInfo(c); break;
                case INFO_BG: drawInfoBg(c); break;
                case EPISODE_PANEL: drawEpisodeList(c); drawEpisode(c); break;
                case PANEL: drawPanel(c); break;
                default: drawQueue(c); drawInbox(c); drawFilterPanel(c); drawDownload(c); drawMenu(c); drawToast(c); break;
            }
            scene.setOffset(0, 0);
        }
    }

    private final Runnable reloadSoon = this::reload;
    private static final long APPS_MAX_AGE_MS = 15 * 60_000;
    private final LauncherApps launcherApps;
    private boolean appsStale = true;
    private int appsVersion, appsGeneration;
    private long appsAt;

    private final TvInputManager.TvInputCallback inputCallback = new TvInputManager.TvInputCallback() {
        @Override public void onInputStateChanged(String inputId, int state) { reloadSoon(); }
        @Override public void onInputAdded(String inputId) { reloadSoon(); }
        @Override public void onInputRemoved(String inputId) { reloadSoon(); }
        @Override public void onInputUpdated(String inputId) { reloadSoon(); }   // a CEC device told its name
    };

    private void reloadSoon() {
        handler.removeCallbacks(reloadSoon);
        handler.postDelayed(reloadSoon, 500);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            wake();
            data.refreshIfStale();
            recs.refreshIfStale();
            watching.refreshStremioIfStale();
            watching.refreshJellyfin(Long.MAX_VALUE);
            series.tick();
            SimklTv.get(getContext()).tick(marksIn);
            updateWatching();
            checkNotices();
            updatePalette();
            checkNight(true);
            updatePicks();      // three new ones every hour
            if (SystemClock.uptimeMillis() - qAt >= Q_SLOW_MS) pollQueue();
            handler.postDelayed(this, 15_000);
        }
    };

    /** A position, an automatic mark or one from Simkl came in: the open page follows. */
    private final Runnable marksIn = () -> {
        if (!running || !infoOpen) return;
        layoutInfoPills();
        if (epOn) {
            layoutEpisodes();
            if (epOpen && epIndex < eps.size()) fillEpisode();
        }
        invalidateOverlays();
        wake();
        if (epIn) spoken.focusMoved();
    };

    HomeView(Activity a) {
        super(a);
        // The shelf's logos (~400 ms) load on their own thread while this one reads the picks (~300 ms).
        java.util.concurrent.FutureTask<List<HomeApps.Item>> firstShelf = new java.util.concurrent.FutureTask<>(() -> HomeApps.shelf(a, false));
        new Thread(firstShelf, "first-shelf").start();
        new Thread(() -> voiceAvailable = android.speech.SpeechRecognizer.isRecognitionAvailable(a), "voice-check").start();   // a PackageManager query: not on a key press
        activity = a;
        FLAG.execute(() -> RemoteKeys.searchFlag(a).delete());   // one left by a crash would keep the Assistant button from Google
        data = HomeData.get(a);
        recs = Recs.get(a);
        click = new Click(a);
        tabs = null;   // static: the names of the view before, whose tabs may have been others
        shelfVisible = HomeApps.shelfVisible(a);
        ui = a.getSharedPreferences(People.prefs("home-ui"), Context.MODE_PRIVATE);
        inbox = Inbox.withoutOldUpdates(Inbox.parse(ui.getString("inbox", ""), System.currentTimeMillis()), Updates.installed(a));   // read a week ago: gone
        if (Kids.on()) inbox.removeIf(o -> !Kids.may(o.key));   // the age was lowered since
        nCount = countText();
        qSeen = Downloads.load(ui.getString("queueSeen", ""));
        tvInputs = (TvInputManager) a.getSystemService(Context.TV_INPUT_SERVICE);
        launcherApps = (LauncherApps) a.getSystemService(Context.LAUNCHER_APPS_SERVICE);
        if (launcherApps != null) launcherApps.registerCallback(packages, handler);
        setFocusable(true);
        sky = new Layer(a, SKY);
        heroLayer = new Layer(a, HERO);
        status = new Layer(a, STATUS);
        platter = new Layer(a, PLATTER);
        tiles = new Layer(a, TILES);
        drawerLayer = new Layer(a, DRAWER);
        watchLayer = new Layer(a, WATCH);
        sheetLayer = new Layer(a, SHEET);
        infoBgLayer = new Layer(a, INFO_BG);
        infoLayer = new Layer(a, INFO);
        epLayer = new Layer(a, EPISODE_PANEL);   // a series' episode panel: moving along its buttons doesn't redraw the page under it
        epLayer.setVisibility(INVISIBLE);
        panelLayer = new Layer(a, PANEL);
        toastLayer = new Layer(a, TOAST);
        // Hardware layers on the GPU: only the one that changed is redrawn; moving, fading and scaling stay cheap.
        // Not on Android 8 to 11: on older GPUs (a Mi Box 3's Mali-450) redrawing and compositing a big layer on every
        // frame cost more than drawing straight to the screen (measured: focus on the picks 33 → 12 ms a frame, the
        // drawer 19 → 17 ms).
        homeLayers = Layers.on(Ui.LAYERS, Ui.LEGACY, true);
        boolean overlayLayers = Layers.on(Ui.LAYERS, Ui.LEGACY, false);
        for (View v : new View[] {heroLayer, status, platter, tiles, drawerLayer, watchLayer}) {
            v.setLayerType(homeLayers ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE, null);
        }
        for (View v : new View[] {sheetLayer, infoBgLayer, infoLayer, epLayer, panelLayer}) {
            v.setLayerType(overlayLayers ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE, null);
        }
        underInfo = new View[] {heroLayer, status, platter, tiles, drawerLayer, watchLayer, sheetLayer};
        AppLog.w("layers: " + (Ui.LEGACY ? "legacy" : homeLayers ? "all" : overlayLayers ? "home" : "none"));
        for (View v : new View[] {sky, heroLayer, status, platter, tiles, drawerLayer, watchLayer, sheetLayer, infoBgLayer, infoLayer, epLayer, panelLayer, toastLayer}) {
            v.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);   // TalkBack reads the items (Spoken)
            addView(v);
        }
        setContentDescription("Free My TV");
        field = new Field(a);
        addView(field);
        // The keyboard must neither push the screen up nor open by itself: the search page asks for it.
        a.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        drawerLayer.setVisibility(INVISIBLE);
        watchLayer.setVisibility(INVISIBLE);
        watching = Watching.get(a);
        series = new SeriesWatch(a, recs, marksIn);
        watching.setListener(() -> {   // a picture is ready, or Stremio's list came in
            if (!running) return;
            watchDirty = true;
            updateWatching();
            wake();
        });
        for (int i = 0; i < topFocus.length; i++) {
            topFocus[i] = new Spring(0.26f, 0.85f, 0);
            topRects[i] = new RectF();
        }
        for (int i = 0; i < VISIBLE; i++) {
            cardFocus[i] = new Spring(0.32f, 0.78f, 0);
            cardWide[i] = new Spring(0.36f, 0.9f, i == 0 ? 1 : 0);
            cardRects[i] = new RectF();
        }
        for (int i = 0; i < menuFocus.length; i++) {
            menuFocus[i] = new Spring(0.26f, 0.85f, 0);
            menuRects[i] = new RectF();
        }
        for (int i = 0; i < infoFocus.length; i++) {
            infoFocus[i] = new Spring(0.26f, 0.85f, 0);
            infoRects[i] = new RectF();
        }
        for (Spring[] row : relFocus) for (int i = 0; i < row.length; i++) row[i] = new Spring(0.26f, 0.85f, 0);
        for (int i = 0; i < epActFocus.length; i++) epActFocus[i] = new Spring(0.22f, 0.85f, 0);
        for (int i = 0; i < nameFocus.length; i++) nameFocus[i] = new Spring(0.26f, 0.85f, 0);
        topRects[SEARCH_SLOT].set(0, 0, 1, 1);
        setLightButtons(HomeApps.topButtons());
        recs.setLight(true);
        checkNight(false);
        sheetLayer.setVisibility(INVISIBLE);
        scene.setMotion(0.6f, 0f);
        updatePalette();
        // First time: right away (a cold start opens with the apps already there); missing logos come from reload().
        List<HomeApps.Item> shelfNow;
        try {
            shelfNow = firstShelf.get();
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            shelfNow = HomeApps.shelf(a, false);   // as before, on this thread
        }
        setShelf(shelfNow);
        setStatusItems(statusList(a));
        setDrawerItems(drawerList(a));
        updateWatching();
    }

    // MARK: - Lifecycle (called by HomeActivity)

    void resume() {
        if (running) return;
        running = true;
        meter.start(activity.getWindow());
        checkWifi.run();
        try {
            connectivity().registerNetworkCallback(new android.net.NetworkRequest.Builder()
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCallback);
        } catch (RuntimeException e) {
            AppLog.w("wifi button: " + e);
        }
        checkNight(false);
        long now = SystemClock.uptimeMillis();
        // Some remotes (Xiaomi's) send one Home press as a burst of 5 to 8, and each one pauses and resumes the home
        // screen: those after the first change nothing, so the lists are read only once.
        boolean again = resumedAt != 0 && now - resumedAt < BURST_MS;
        resumedAt = now;
        lastNanos = 0;
        lastStep = 0;
        data.addListener(this);
        recs.addListener(this);
        data.refreshIfStale();
        recs.refreshIfStale();
        Photos.importInbox(getContext(), ownReady);   // photos a computer just sent
        updateWatching();   // what was played while an app was open
        watching.refreshStremioIfStale();
        watching.refreshJellyfin(30_000);   // back from its app: where you stopped
        series.tick();
        SimklTv.get(getContext()).tick(marksIn);
        if (tvInputs != null) tvInputs.registerCallback(inputCallback, handler);
        handler.postDelayed(tick, 15_000);
        if (qOpen || SystemClock.uptimeMillis() - qAt >= Q_SLOW_MS) pollQueue();
        checkNotices();
        if (!again) reload();
        updatePalette();
        recs.back();   // more than an hour away: new rows
        updatePicks();
        if (restorePending) restoreState();
        if (sheetOpen) closeSheet();
        if (searchOpen) updateResults();   // what came in while the recognizer (or an app) was on top
        sheet.snap(sheet.target);
        motionDirty = true;
        invalidateAll();
        idle = false;
        Choreographer.getInstance().postFrameCallback(this);
        spoken.readAgain();
        if (!again && !picksOn() && !Kids.on()) announceForAccessibility(Ui.tr("Add your free TMDB key in Free My TV → Connected Services to see picks here"));
    }

    boolean isRunning() { return running; }

    /**
     * Where you were (the tab, the zone, the focused card or app), saved when the home screen pauses and put back when
     * it comes up again: opening an app and coming back lands on the same card, and so does a restart of the home
     * screen's process (Android stops it behind a big app on a 2.4 GB TV).
     */
    private void saveState() {
        SharedPreferences.Editor e = ui.edit().putString("tab", tabList.get(Math.min(tab, nTabs() - 1)).id).putInt("zone", zone);
        e.putString("card", zone == Z_CARDS && cardIndex < cards.size() ? Recs.key(cards.get(cardIndex)) : "");
        e.putInt("slot", zone == Z_CARDS ? slotOf(cardIndex) : 0);
        e.putString("app", zone == Z_SHELF && shelfIndex < shelf.size() ? String.valueOf(shelf.get(shelfIndex).key) : "");
        e.putInt("top", zone == Z_TOP ? topIndex : -1);
        e.putInt("watch", zone == Z_WATCH ? watchIndex : -1);
        keepPlace();
        for (java.util.Map.Entry<String, String[]> at : tabPlace.entrySet()) e.putString(PLACE + at.getKey(), at.getValue()[0] + "\n" + at.getValue()[1]);
        e.apply();
    }

    private boolean restorePending = true;   // once, at the first resume (the lists are read by then)

    private void restoreState() {
        restorePending = false;
        String tabId = ui.getString("tab", "");
        for (int i = 0; i < nTabs(); i++) if (tabList.get(i).id.equals(tabId)) selectTab(i);
        for (java.util.Map.Entry<String, ?> at : ui.getAll().entrySet()) {   // after selectTab, which noted the first tab's row at its start
            String[] place = at.getKey().startsWith(PLACE) ? String.valueOf(at.getValue()).split("\n") : null;
            if (place != null && place.length == 2) tabPlace.put(at.getKey().substring(PLACE.length()), place);
        }
        restorePlace();
        int z = ui.getInt("zone", Z_SHELF);
        if (z == Z_CARDS && picksOn()) {
            String key = ui.getString("card", "");
            int n = cards.size(), at = -1;
            for (int i = 0; i < n; i++) if (Recs.key(cards.get(i)).equals(key)) at = i;
            if (at >= 0) {   // the same card in the same slot (the hour may have moved the set on: then the first one)
                zone = Z_CARDS;
                cardIndex = at;
                cardStart = Math.max(0, Math.min(n - VISIBLE, at - Math.min(ui.getInt("slot", 0), VISIBLE - 1)));
                heroDirty = true;
                rowMoved();
            }
        } else if (z == Z_TOP && picksOn()) {
            int top = ui.getInt("top", -1);
            if (top >= 0 && (top < nTabs() || top == SEARCH_SLOT || (top >= TABS && top < TABS + lightButtons.size()))) {
                zone = Z_TOP;
                topIndex = top < nTabs() ? tab : top;
            }
        } else if (z == Z_SHELF) {
            String key = ui.getString("app", "");
            for (int i = 0; i < shelf.size(); i++) if (String.valueOf(shelf.get(i).key).equals(key)) { shelfIndex = i; appHeld = true; }
        } else if (z == Z_WATCH && !watchItems.isEmpty()) {   // back from a title opened from the row: the row, on that card
            openWatch();
            watchIndex = Math.max(0, Math.min(watchItems.size() - 1, ui.getInt("watch", 0)));
            peek.snap(1);
            motionDirty = true;
        }
        retarget(true);
    }

    void pause() {
        if (!running) return;
        running = false;
        if (speech != null) {   // an app or the screensaver came over: the microphone is let go
            speech.destroy();
            speech = null;
            listening = false;
        }
        if (pulling) unpull();
        saveState();
        recs.left();
        cancelReorder(true);
        handler.removeCallbacks(holdStart);
        handler.removeCallbacks(followCard);
        handler.removeCallbacks(checkWifi);
        try {
            connectivity().unregisterNetworkCallback(wifiCallback);
        } catch (RuntimeException ignored) {   // never registered
        }
        meter.stop();
        okHeld = holdArmed = false;
        Choreographer.getInstance().removeFrameCallback(this);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(reloadSoon);
        handler.removeCallbacks(qPoll);
        qSession++;   // an answer still on its way is dropped
        qBusy = false;
        data.removeListener(this);
        recs.removeListener(this);
        if (tvInputs != null) tvInputs.unregisterCallback(inputCallback);
    }

    void destroy() {
        pause();
        handler.removeCallbacks(preloadOtherTabs);
        if (launcherApps != null) launcherApps.unregisterCallback(packages);
        click.release();
    }

    /**
     * Home pressed: an open page (Info, Search, All Apps, a menu) closes; the tab stays, and so does the focus on a
     * card or a tab (the user's ask). Pressed on the home screen itself (`animated`), the drawer and the Continue
     * Watching row close too and a focus anywhere else goes to the first app; pressed in another app, the rest is as
     * you left it.
     */
    void reset(boolean animated) {
        wake();
        cancelReorder(!animated);
        boolean page = infoOpen || searchOpen || menuOpen || sheetOpen || qOpen || nOpen || fOpen;
        if (fOpen) closeFilters(true);
        if (qOpen) closeQueue(true);
        if (nOpen) closeInbox(true);
        if (infoOpen) closeInfo();
        if (searchOpen) closeSearch();
        if (menuOpen) closeMenu();
        if (!animated || page || zone == Z_CARDS || zone == Z_TOP) {
            if (sheetOpen) closeSheet();
            if (!animated) {   // coming from an app: the page is simply gone, not seen fading
                info.snap(0);
                dl.snap(0);
                menu.snap(0);
            }
            retarget(!animated);
            motionDirty = true;
            return;
        }
        zone = Z_SHELF;
        shelfIndex = 0;
        cardHeld = appHeld = false;
        sheetOpen = false;
        drawerOpen = false;
        peekOpen = false;
        if (animated) {
            sheet.target = 0;
            drawer.target = 0;
            peek.target = 0;
        } else {
            sheet.snap(0);
            drawer.snap(0);
            peek.snap(0);
        }
        if (pickIndex != 0 && !picks.isEmpty()) {
            pickIndex = 0;
            updatePicks();
        }
        retarget(!animated);
        motionDirty = true;
    }

    /** The round buttons at the top right (Settings > Top Buttons), with their names in the current language. */
    private void setLightButtons(List<HomeApps.Item> list) {
        int had = 0, has = (queue.isEmpty() ? 0 : 1) + (inbox.isEmpty() ? 0 : 1);
        while (had < lightButtons.size() && (lightButtons.get(had).kind == HomeApps.DOWNLOADS || lightButtons.get(had).kind == HomeApps.NOTICES)) had++;
        lightButtons.clear();
        if (!queue.isEmpty()) lightButtons.add(HomeApps.downloads());   // first, and only while something is downloading
        if (!inbox.isEmpty()) {   // then the bell, while it has notifications
            HomeApps.Item bell = HomeApps.notices();
            int unread = Inbox.unread(inbox);
            if (unread > 0) bell.label = Ui.trf("Notifications · {n} new", "n", unread);
            lightButtons.add(bell);
        }
        lightButtons.addAll(list);
        if (had != has && zone == Z_TOP && topIndex != SEARCH_SLOT && topIndex >= TABS) {   // the focused button keeps the focus as Downloads and the bell come or go
            topIndex = Math.max(TABS, topIndex + has - had);
            retarget(true);
        }
        if (zone == Z_TOP && topIndex != SEARCH_SLOT && topIndex >= TABS + lightButtons.size()) {
            topIndex = lightButtons.isEmpty() ? nTabs() - 1 : TABS + lightButtons.size() - 1;
            if (topIndex < TABS && !picksOn()) zone = Z_SHELF;   // without the picks the tabs can't hold focus
            else if (topIndex < TABS) selectTab(topIndex);
            retarget(true);
        }
        layoutLight();
        statusDirty = true;
    }

    /** The tab names. A choice made on a tab gives a new array: the tabs and the filter panel are laid out again. */
    private String[] tabs() {
        int state = recs.choices;
        if (tabsGeneration != Ui.generation || tabs == null || tabs.length != tabList.size() || state != tabsChoices) {
            tabs = new String[tabList.size()];
            for (int i = 0; i < tabs.length; i++) tabs[i] = tabName(tabList.get(i));
            tabsGeneration = Ui.generation;
            tabsChoices = state;
        }
        return tabs;
    }

    private boolean tabMixed;   // the open tab has titles of several languages: the large card says which

    /** The title's original language by name, or "" when TMDB gives none or a code nobody names ("xx", "cn"). */
    private static String languageName(Recs.Pick p) {
        if (p.lang == null || p.lang.isEmpty()) return "";
        String name = Ui.contentLanguage(p.lang);
        return name.equalsIgnoreCase(p.lang) ? "" : name;
    }

    private static final long NEW_FOR = 365 * 86_400_000L;
    private static java.text.SimpleDateFormat monthFormat;
    private static int monthFormatAt = -1;

    /** "Dec 2026", as the app's language writes a month and a year. */
    private static String monthYear(long at) {
        if (monthFormat == null || monthFormatAt != Ui.generation) {
            monthFormat = new java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Ui.locale(), "yMMM"), Ui.locale());
            monthFormat.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));   // release dates are UTC days
            monthFormatAt = Ui.generation;
        }
        return monthFormat.format(new java.util.Date(at));
    }

    /**
     * The line under a card: when it came out (the month too in its first year, then the year alone; a title to come
     * says its date), its language on a tab of several (`mixed`), then the rest. Made once per title, line and app language.
     */
    private static String cardMeta(Recs.Pick p, boolean mixed) {
        String meta = metaOf(p);
        int year = p.upcoming() ? 0 : p.year > 0 ? p.year : p.releasedAt > 0 ? (int) (1970 + p.releasedAt / 31_556_952_000L) : 0;
        boolean recent = year > 0 && p.releasedAt > 0 && System.currentTimeMillis() - p.releasedAt < NEW_FOR;
        long when = recent ? p.releasedAt : year;
        if (p.langMetaOf != meta || p.langMetaAt != Ui.generation || p.langMetaMixed != mixed || p.langMetaWhen != when) {
            StringBuilder s = new StringBuilder();
            if (year > 0 && (p.addedAt > 0 || !meta.contains(String.valueOf(year)))) s.append(recent ? monthYear(p.releasedAt) : String.valueOf(year));   // "Released Dec 3, 2026" says it already
            String language = mixed && (p.torrent.isEmpty() || p.torrent.startsWith("|")) ? languageName(p) : "";   // a TamilRock film says its posts' languages
            if (!language.isEmpty()) s.append(s.length() == 0 ? "" : " · ").append(language);
            if (!meta.isEmpty()) s.append(s.length() == 0 ? "" : " · ").append(meta);
            p.langMeta = s.toString();
            p.langMetaOf = meta;
            p.langMetaAt = Ui.generation;
            p.langMetaMixed = mixed;
            p.langMetaWhen = when;
        }
        return p.langMeta;
    }

    private static final int COPY_CINEMA = 0xFFF0BD62, COPY_GOOD = 0xFF8FE0B4;

    /** The line under a card. A film of the TamilRock list says its copy: "Tamil, Telugu · HD · 1080p, 720p · 2 days ago". */
    private static String metaOf(Recs.Pick p) {
        if (p.fav || p.myRating > 0) return mineLine(p);
        if (p.torrent.isEmpty()) return p.meta == null ? "" : p.meta;
        long minute = System.currentTimeMillis() / 60_000;
        if (p.feedLine == null || p.feedLineAt != minute || p.feedLineGen != Ui.generation) {
            String[] parts = p.torrent.split("\\|", -1);
            StringBuilder s = new StringBuilder();
            if (parts.length > 1) parts[1] = p.copy();   // CAM, HD or BluRay
            for (String part : parts) if (!part.isEmpty()) s.append(s.length() == 0 ? "" : " · ").append(part);
            if (p.postedAt > 0) s.append(s.length() == 0 ? "" : " · ").append(agoText(Math.max(0, minute * 60_000 - p.postedAt)));
            p.feedLine = s.toString();
            p.feedSource = parts.length > 1 ? parts[1] : "";
            p.feedLineAt = minute;
            p.feedLineGen = Ui.generation;
        }
        return p.feedLine;
    }

    private static final int HEART = 0xFFFF453A;   // Apple's red

    /** A title of the Favorites list: "Loved it · added 3 days ago" (your word for it, when it joined; a heart is on its card). */
    private static String mineLine(Recs.Pick p) {
        long minute = System.currentTimeMillis() / 60_000;
        String stamp = p.fav + "," + p.myRating + "," + p.addedAt;   // feedSource holds it here: this list's titles have no copy
        if (p.feedLine == null || p.feedLineAt != minute || p.feedLineGen != Ui.generation || !stamp.equals(p.feedSource)) {
            StringBuilder s = new StringBuilder(p.myRating > 0 ? ratingWord(p.myRating) : "");
            if (Outbox.dated(p.addedAt)) {
                long ago = Math.max(0, minute * 60_000 - p.addedAt);
                String when = ago < 60 * 86_400_000L ? agoText(ago) : monthYear(p.addedAt);
                s.append(s.length() == 0 ? "" : " · ").append(p.fav ? Ui.trf("added {when}", "when", when) : Ui.trf("watched {when}", "when", when));
            }
            p.feedLine = s.toString();
            p.feedSource = stamp;
            p.feedLineAt = minute;
            p.feedLineGen = Ui.generation;
        }
        return p.feedLine;
    }

    /** Your rating as the Watched pills say it; one given on TMDB's site falls on the nearest pill. */
    private static String ratingWord(int rating) {
        return menuLabel(rating >= 9 ? "rate:10" : rating >= Outbox.TOP_RATING ? "rate:8" : rating >= 5 ? "rate:6" : "rate:4");
    }

    /** That line with the copy's name in its colour: a cinema print amber, HD and BluRay green. */
    private static void drawMeta(Canvas c, Recs.Pick p, String text, float x, float y, Paint paint) {
        String source = p.torrent.isEmpty() ? "" : p.feedSource;
        int at = source == null || source.isEmpty() ? -1 : text.indexOf(source);
        int tint = at < 0 ? 0 : source.equals(Releases.CAM) ? COPY_CINEMA : COPY_GOOD;
        if (tint == 0) {
            c.drawText(text, x, y, paint);
            return;
        }
        int end = at + source.length(), color = paint.getColor();
        c.drawText(text, 0, at, x, y, paint);
        x += paint.measureText(text, 0, at);
        paint.setColor(tint);
        paint.setAlpha(color >>> 24);
        c.drawText(text, at, end, x, y, paint);
        x += paint.measureText(text, at, end);
        paint.setColor(color);
        c.drawText(text, end, text.length(), x, y, paint);
    }

    /** A tab is named after the list it shows: with the filter panel closed, nothing else says "Top rated", or "South Indian". */
    private String tabName(Tabs.Tab t) {
        if (t.trending) {
            String[] on = recs.tabLanguages(t).split(",");
            return (Recs.rated(recs.trendingWindow()) ? menuLabel("mode:rated") : t.name())
                    + (on[0].isEmpty() ? "" : " · " + menuLabel("lang:" + on[0]) + (on.length > 1 ? " +" + (on.length - 1) : ""));
        }
        if (t.other && !recs.otherWhen().isEmpty()) return menuLabel("when:" + recs.otherWhen());
        if (t.watchlist && !recs.listSide().isEmpty()) return menuLabel("side:" + recs.listSide());
        return t.name();
    }

    private int nTabs() {
        return tabList.size();
    }

    /** Home Settings (another process) changed the tabs: read them again; the selected tab stays if it is still there. */
    private void refreshTabs() {
        boolean jellyfin = JellyfinUser.on();   // My library comes and goes with it
        if (Prefs.version == tabsVersion && jellyfin == tabsJellyfin) return;
        tabsVersion = Prefs.version;
        List<Tabs.Tab> list = Tabs.enabled();
        if (list.equals(tabList) && jellyfin == tabsJellyfin) return;
        tabsJellyfin = jellyfin;
        String current = tab < tabList.size() ? tabList.get(tab).id : "";
        tabList = list;
        tabs = null;
        tab = 0;
        for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(current)) tab = i;
        if (zone == Z_TOP && topIndex < TABS) topIndex = Math.min(topIndex, nTabs() - 1);
        layoutLight();
        updateCards();
        heroDirty = statusDirty = true;
        retarget(true);
    }

    @Override public void onData() {
        wake();
        updatePalette();
        checkNight(true);
        layoutStatus();
        heroDirty = statusDirty = drawerDirty = true;
        platter.invalidate();
    }

    @Override public void onRecs() {
        wake();
        updatePicks();
        updateResults();
        if (infoOpen && infoPick != null && infoPhoto == null && !infoPhotoComing && infoPhotoWaitSince != 0 && recs.readyImage(infoPick) != null) loadInfoPhoto(infoPick);   // the download finished
        if (infoOpen && infoPick != null) {   // its collection and more like it came in (an anime's franchise: a second time)
            if (infoPills[2] != null && ((infoPick.imdb > 0) == infoPills[1].isEmpty() || (infoPick.tomato > 0) == infoPills[2].isEmpty())) layoutInfo();   // JustWatch's ratings came in
            Recs.InfoRows r = recs.related(infoPick);
            if (r != null && r != infoRel) {
                infoRel = r;
                layoutInfo();   // the line saying what it was made from
                layoutRel();
                aimRel(true);
                relIn.target = 1;
            }
            loadEpisodes();
            if (epOpen && epIndex < eps.size()) fillEpisode();   // the episode's own link came in: the button says so
        }
        if (infoOpen || menuOpen) invalidateOverlays();   // a title's picture or details came in
    }

    private void invalidateAll() {
        for (View v : new View[] {sky, heroLayer, status, platter, tiles, drawerLayer}) v.invalidate();
    }

    // MARK: - Size and layers

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        float kk = width / 1920f;
        measure(sky, width, height);
        measure(heroLayer, width, Math.round(790 * kk));
        measure(status, Math.round(1160 * kk), Math.round(240 * kk));
        // Sized to what they draw (the glass and its shadow; the grown tiles and their shadows): smaller layers are
        // cheaper for the GPU to composite on every frame of the drawer animation.
        measure(platter, width, Math.round(320 * kk));
        measure(tiles, width, Math.round(270 * kk));
        measure(drawerLayer, width, Math.round(600 * kk));
        measure(watchLayer, width, Math.round(440 * kk));
        measure(sheetLayer, width, height);
        measure(infoBgLayer, width, height);
        measure(infoLayer, width, height);
        measure(epLayer, width, height);
        measure(panelLayer, width, height);
        measure(toastLayer, width, height);   // full screen: the toasts at the top, the card's menu where its card is
        measure(field, Math.round(S_FIELD_W * kk), Math.round(S_FIELD_H * kk));
        setMeasuredDimension(width, height);
    }

    private static void measure(View v, int width, int height) {
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l, height = b - t;
        float kk = width / 1920f;
        sky.layout(0, 0, width, height);
        place(heroLayer, 0, 0);
        place(status, width - status.getMeasuredWidth(), 0);
        place(platter, 0, Math.round(750 * kk));
        place(tiles, 0, Math.round(790 * kk));
        place(drawerLayer, 0, Math.round(470 * kk));
        place(watchLayer, 0, Math.round(640 * kk));
        sheetLayer.layout(0, 0, width, height);
        sheetLayer.setPivotX(width / 2f);
        sheetLayer.setPivotY(height / 2f);
        infoBgLayer.layout(0, 0, width, height);
        infoLayer.layout(0, 0, width, height);
        epLayer.layout(0, 0, width, height);
        panelLayer.layout(0, 0, width, height);
        toastLayer.layout(0, 0, width, height);
        place(field, Math.round((1920 - S_FIELD_W - 20 - L_BUTTON) / 2 * kk), Math.round(S_FIELD_TOP * kk));
    }

    private static void place(View v, int x, int y) {
        v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        w = width;
        h = height;
        k = w / 1920f;
        screen.set(0, 0, w, h);
        scene.setSize(w, h);
        makePaints();
        gridLabels = null;
        clockMinute = -1;
        updateClock();
        Symbols.warm(getContext(), "bell", 26 * k);
        for (String sym : new String[] {"check", "bell", "power", "clean"}) {
            Symbols.warm(getContext(), sym, 26 * k);
            Symbols.warm(getContext(), sym, 28 * k);
        }
        layoutShelf();
        layoutStatus();
        layoutDrawer();
        layoutLight();
        layoutWatch();
        hero = null;
        heroFrom = null;
        updatePicks();
        motionDirty = true;
        wake();
    }

    private void makePaints() {
        labelPaint = Ui.text(Ui.medium, 25 * k, 0xC7FFFFFF);
        labelPaint.setLetterSpacing(0.1f);
        titlePaint = new TextPaint(Ui.text(Ui.displayMedium, 76 * k, 0xFFFFFFFF));
        titlePaint.setLetterSpacing(0.005f);
        metaPaint = Ui.text(Ui.medium, 29 * k, 0xD1FFFFFF);
        metaPaint.setLetterSpacing(0.014f);
        clockPaint = Ui.numbers(Ui.thin, 176 * k, 0xFFFFFFFF);
        clockPaint.setLetterSpacing(-0.01f);
        for (Paint p : new Paint[] {labelPaint, titlePaint, metaPaint, clockPaint}) p.setShadowLayer(22 * k, 0, 2 * k, 0x59000000);
        lTitle = Ui.text(Ui.displayHeavy, 66 * k, L_INK);
        lTitle.setLetterSpacing(TITLE_SPACING);
        lTab = Ui.text(Ui.medium, 30 * k, L_DIM);
        lTabOn = Ui.text(Ui.semibold, 30 * k, L_INK);
        lCardTitle = Ui.text(Ui.semibold, 31 * k, L_INK);
        lCardTitle.setLetterSpacing(0.012f);
        lCardMeta = Ui.text(Ui.medium, 25 * k, L_DIM);
        wTitle = Ui.text(Ui.semibold, 27 * k, L_INK);
        wTitle.setLetterSpacing(0.01f);
        wMeta = Ui.text(Ui.medium, 22 * k, L_DIM);
        lScore = Ui.numbers(Ui.semibold, 20 * k, 0xFFFFFFFF);
        scorePill = new Paint(Paint.ANTI_ALIAS_FLAG);
        scorePill.setColor(0xA6000000);
        lQuote = Ui.numbers(Ui.regular, 21 * k, L_FAINT);
        lTip = Ui.text(Ui.semibold, 25 * k, L_INK);
        lTip.setTextAlign(Paint.Align.CENTER);
        lDate = Ui.text(Ui.semibold, 34 * k, L_DIM);
        lClock = Ui.numbers(Ui.light, 200 * k, L_INK);
        lClock.setLetterSpacing(-0.01f);
        lWeather = Ui.text(Ui.medium, 34 * k, L_DIM);
        lClockQuote = Ui.numbers(Ui.medium, 28 * k, L_DIM);
        lightGradient = null;
        buttonPaint = Ui.text(Ui.semibold, 29 * k, INK);
        capsuleText = Ui.numbers(Ui.medium, 29 * k, 0xF2FFFFFF);
        tipPaint = Ui.text(Ui.semibold, 25 * k, 0xF2FFFFFF);
        tipPaint.setTextAlign(Paint.Align.CENTER);
        tipPaint.setShadowLayer(16 * k, 0, 1 * k, 0x99000000);
        // Quotes: a subtle detail, smaller and dimmer than the rest.
        quotePaint = Ui.numbers(Ui.regular, 21 * k, 0xB8FFFFFF);
        quotePaint.setShadowLayer(14 * k, 0, 1 * k, 0x99000000);
        staleQuote = Ui.text(Ui.medium, 21 * k, 0x99FFFFFF);
        staleQuote.setTextAlign(Paint.Align.RIGHT);
        rowTitle = Ui.text(Ui.semibold, 25 * k, 0xB3FFFFFF);
        drawerLabel = Ui.text(Ui.medium, 23 * k, 0xEBFFFFFF);
        drawerLabel.setTextAlign(Paint.Align.CENTER);
        cardTitle = Ui.text(Ui.semibold, 25 * k, 0xB3FFFFFF);
        cardText = Ui.text(Ui.medium, 29 * k, 0xF2FFFFFF);
        cardDim = Ui.numbers(Ui.medium, 23 * k, 0xADFFFFFF);
        cardDimRight = Ui.text(Ui.medium, 21 * k, 0x99FFFFFF);
        cardDimRight.setTextAlign(Paint.Align.RIGHT);
        bigTemp = Ui.numbers(Ui.light, 100 * k, 0xFFFFFFFF);
        hourPaint = Ui.numbers(Ui.medium, 22 * k, 0xADFFFFFF);
        hourPaint.setTextAlign(Paint.Align.CENTER);
        hourTemp = Ui.numbers(Ui.medium, 26 * k, 0xF2FFFFFF);
        hourTemp.setTextAlign(Paint.Align.CENTER);
        pricePaint = Ui.numbers(Ui.medium, 26 * k, 0xF2FFFFFF);
        pricePaint.setTextAlign(Paint.Align.RIGHT);
        changePaint = Ui.numbers(Ui.semibold, 21 * k, 0xFFFFFFFF);
        changePaint.setTextAlign(Paint.Align.CENTER);
        sheetTitle = Ui.text(Ui.displaySemibold, 40 * k, 0xFFFFFFFF);
        sheetTitle.setTextAlign(Paint.Align.CENTER);
        gridLabel = new TextPaint(Ui.text(Ui.medium, 24 * k, 0x99FFFFFF));
        gridLabel.setTextAlign(Paint.Align.CENTER);
        iTitle = new TextPaint(Ui.text(Ui.displaySemibold, 60 * k, 0xFFFFFFFF));
        iMeta = Ui.text(Ui.medium, 27 * k, 0xB3FFFFFF);
        iBody = new TextPaint(Ui.text(Ui.regular, 29 * k, 0xE6FFFFFF));
        iLabel = Ui.text(Ui.semibold, 25 * k, 0xF2FFFFFF);
        iChip = Ui.text(Ui.semibold, 24 * k, 0xFFFFFFFF);
        iTile = Ui.text(Ui.semibold, 30 * k, 0xFFFFFFFF);
        iLabel.setTextAlign(Paint.Align.CENTER);
        iPill = Ui.numbers(Ui.semibold, 24 * k, 0xFFFFFFFF);
        iPillNote = Ui.numbers(Ui.medium, 22 * k, 0x99FFFFFF);
        iLogo = Ui.text(Ui.semibold, 15 * k, 0xFF000000);
        iLogo.setFakeBoldText(true);
        iCredLabel = Ui.text(Ui.semibold, 21 * k, 0x80FFFFFF);
        iCredLabel.setLetterSpacing(0.12f);
        iCredName = new TextPaint(Ui.text(Ui.semibold, 30 * k, 0xFFFFFFFF));
        rHead = Ui.text(Ui.displaySemibold, 34 * k, 0xFFFFFFFF);
        rHeadNote = Ui.text(Ui.medium, 25 * k, 0x8CFFFFFF);
        rCrumb = new TextPaint(Ui.text(Ui.displaySemibold, 44 * k, 0xEBFFFFFF));
        rTitle = new TextPaint(Ui.text(Ui.semibold, 25 * k, 0xE6FFFFFF));
        rSub = Ui.text(Ui.medium, 21 * k, 0x80FFFFFF);
        rTag = Ui.text(Ui.semibold, 18 * k, 0xFFFFFFFF);
        ePanBody = new TextPaint(Ui.text(Ui.regular, 25 * k, 0xE0FFFFFF));
        tmdbLogo = new LinearGradient(0, 0, logoWidth(0), 0, 0xFF90CEA1, 0xFF01B4E4, Shader.TileMode.CLAMP);
        dTitle = Ui.text(Ui.displaySemibold, 40 * k, 0xFFFFFFFF);
        dName = new TextPaint(Ui.text(Ui.semibold, 26 * k, 0xFFFFFFFF));
        dMeta = Ui.text(Ui.medium, 22 * k, 0xB3FFFFFF);
        dlPanel.set(210 * k, 64 * k, 1710 * k, 1016 * k);
        dSub = new TextPaint(Ui.text(Ui.medium, 26 * k, 0xB3FFFFFF));
        Symbols.warm(getContext(), "star", 18 * k);
        qPanel.set(Q_LEFT * k, 0, 2040 * k, 1080 * k);
        fPanel.set(F_LEFT * k, 0, 2040 * k, 1080 * k);   // past the right edge: only its left corners are round
        for (String symbol : new String[] {"pause", "play", "bolt", "delete", "close", "swap"}) Symbols.warm(getContext(), symbol, 26 * k);
        for (String symbol : new String[] {"language", "genre", "quality", "filter_off", "shuffle", "videocam", "disc", "heart", "sort", "hq", "full_hd", "4k"}) Symbols.warm(getContext(), symbol, 24 * k);
        for (String symbol : new String[] {"pause", "warning", "download"}) Symbols.warm(getContext(), symbol, 15 * k);
        layoutQueue();
        infoTitle = infoOverview = null;
        if (infoPick != null) layoutInfo();
        if (dlOpen) layoutDownload();
        sQuery = Ui.text(Ui.medium, 32 * k, 0xEBFFFFFF);
        sHint = Ui.text(Ui.medium, 32 * k, 0x80FFFFFF);
        sPill = Ui.text(Ui.medium, 28 * k, 0xEBFFFFFF);
        sMeta = new TextPaint(Ui.text(Ui.medium, 22 * k, 0x99FFFFFF));
        sTitle = new TextPaint(Ui.text(Ui.semibold, 27 * k, 0xD9FFFFFF));
        sTitle.setLetterSpacing(0.01f);
        resultLabels = resultMetas = null;
        toastPaint = new TextPaint(Ui.text(Ui.medium, 26 * k, 0xF2FFFFFF));
        shadow.setMaskFilter(new BlurMaskFilter(SHADOW_BLUR * k, BlurMaskFilter.Blur.NORMAL));
        shadowSoft.setMaskFilter(new BlurMaskFilter(12 * k, BlurMaskFilter.Blur.NORMAL));
        shadowDeep.setMaskFilter(new BlurMaskFilter(DEEP_BLUR * k, BlurMaskFilter.Blur.NORMAL));
        halo.setMaskFilter(new BlurMaskFilter(22 * k, BlurMaskFilter.Blur.NORMAL));
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2 * k);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(2.5f * k);
    }

    // MARK: - Frames: 60 per second while something moves; nothing is redrawn when still

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        syncSearchFlag();
        float dt = lastNanos == 0 ? 1 / 60f : Math.min(0.05f, (frameTimeNanos - lastNanos) / 1e9f);
        // What the last frame redrew is known now (its layers drew after its callback): told to the meter with its time.
        if (drewAt != 0) meter.drew(drewAt, drewLayers);
        drewAt = frameTimeNanos;
        drewLayers = 0;
        long gap = idle || lastNanos == 0 ? 0 : (frameTimeNanos - lastNanos) / 1_000_000;   // the idle loop's one frame a second isn't late
        lastNanos = frameTimeNanos;
        long up = SystemClock.uptimeMillis();

        settleWhileSliding();
        boolean tilesMoving = step(tileFocus, dt);
        if (reorderAnim) tilesMoving |= stepReorder(dt, up);
        boolean statusMoving = step(statusFocus, dt);
        boolean heroMoving = heroFocus.step(dt);
        boolean topMoving = step(topFocus, dt), cardsMoving = step(cardFocus, dt), wideMoving = step(cardWide, dt);
        boolean slideMoving = slide.step(dt), menuMoving = menu.step(dt) | step(menuFocus, dt);
        if (!cardsLoading) loadingSince = 0;
        else if (loadingSince == 0) loadingSince = up;
        // Skeletons sweep, the start spinner turns; a picture that never comes (a failed download) stops the sweep after 20 s.
        boolean shimmering = ((cardsLoading && up - loadingSince < 20_000) || (startupShown && !startupDone)) && !covered() && !infoOpen;
        cardsLoading = false;
        if (shimmering) heroLayer.invalidate();
        // The photo's layer: only while the photo fades in, a skeleton stands in for it, or the page slides to its rows.
        boolean infoScrolling = infoScroll.step(dt);
        // The slide darkens the photo in BG_STEPS steps: redrawn on every frame, the full-screen photo and its scrims made the slide 66-77 ms a frame
        float bgSlide = Math.round(Ui.clamp(infoScroll.value) * BG_STEPS) / (float) BG_STEPS;
        boolean infoBgMoving = bgSlide != infoBgSlide | (infoPhoto != null && up - infoPhotoAt < PHOTO_FADE_MS + 40)
                | (infoOpen && infoPhoto == null && infoPhotoWaitSince != 0 && up - infoPhotoWaitSince < 20_000);
        infoBgSlide = bgSlide;
        // The page fades in and out as it was drawn (the layers' alpha and place): no redraw for that, nor for the photo's own layer
        boolean infoFading = info.step(dt);
        boolean infoMoving = (infoFaded && !infoFading) | step(infoFocus, dt) | infoMore.step(dt) | infoScrolling
                | step(nameFocus, dt) | relIn.step(dt) | step(relSlide, dt) | step(relFocus[0], dt) | step(relFocus[1], dt) | (infoOpen && (relShimmer || relRunning))
                | (infoOpen && infoStreamPending);
        infoFaded = infoFading;   // once more as the fade ends: its glass was drawn 24 px lower
        boolean panelMoving = dl.step(dt) | q.step(dt) | n.step(dt) | fp.step(dt);   // a panel opens or closes
        boolean dlMoving = panelMoving | dlFocus.step(dt) | dlScroll.step(dt) | dlFilter.step(dt);
        boolean dlSweeping = dlOpen && (dlState == D_LOADING || dlSending);   // the loading light runs every frame; open and resting, nothing
        dlMoving |= qFocus.step(dt) | qScroll.step(dt) | qMenu.step(dt) | qMenuFocus.step(dt) | nFocus.step(dt) | nScroll.step(dt) | nClear.step(dt) | fpFocus.step(dt);
        dlSweeping |= qOpen && qImporting;   // an import's bar moves
        if (!dlOpen && dl.value <= 0.001f && !dlItems.isEmpty()) {   // faded out: the list goes
            dlRows = new ArrayList<>();
            dlItems = new ArrayList<>();
        }
        if (!infoOpen && info.value <= 0.001f) infoPhoto = null;   // faded out: its GPU memory goes
        if (wideMoving) layoutCards();
        if (topMoving) status.invalidate();
        // Only while they move: redrawn every frame while merely open, the Info page cost the TV ~50% of a core.
        // The Info page has its own layer: a panel over it (releases, Downloads, the bell) moves without redrawing the page.
        int infoShown = infoOpen || info.value > 0.001f ? VISIBLE : INVISIBLE;   // closed: no full-screen layers kept on the GPU
        boolean under = infoOpen && info.value > 0.999f;   // the page is opaque and fully open: the home screen under it isn't blended every frame
        if (under != homeUnder) {
            homeUnder = under;
            sky.setVisibility(under ? INVISIBLE : VISIBLE);
            motionDirty = true;   // updateMotion hides or shows the rest
        }
        int underList = infoShown == VISIBLE && epIn && epView.value > 0.999f ? INVISIBLE : infoShown;   // the episodes' list covers the page: two full-screen layers less to blend
        infoBgLayer.setVisibility(underList);
        infoLayer.setVisibility(underList);
        infoBgLayer.setAlpha(Ui.clamp(info.value));   // the page fades as two layers: no offscreen copy of it per frame
        infoLayer.setAlpha(Ui.clamp(info.value));
        infoLayer.setTranslationY((1 - Ui.clamp(info.value)) * 24 * k);
        if (infoBgMoving) infoBgLayer.invalidate();
        if (infoMoving) infoLayer.invalidate();
        boolean epMoving = epPan.step(dt) | step(epActFocus, dt) | step(epFocus, dt) | epSlide.step(dt) | epChip.step(dt) | epView.step(dt);
        epLayer.setVisibility(infoShown == VISIBLE && (epIn || epOpen || epView.value > 0.001f || epPan.value > 0.001f) ? VISIBLE : INVISIBLE);
        epLayer.setAlpha(Ui.clamp(info.value));
        if (epMoving) epLayer.invalidate();
        // So has a panel's dim and glass, while it is the only one open: moving along its list redraws the rows, not
        // the glass (measured: ~45 ms of GPU a frame, every frame late).
        boolean apart = (dl.value > 0.001f ? 1 : 0) + (q.value > 0.001f ? 1 : 0) + (n.value > 0.001f ? 1 : 0) + (fp.value > 0.001f ? 1 : 0) == 1;
        panelLayer.setVisibility(apart ? VISIBLE : INVISIBLE);
        if (apart != panelApart) {
            panelApart = apart;
            toastLayer.invalidate();
        }
        if (apart && panelMoving) panelLayer.invalidate();
        if (menuMoving || dlMoving || dlSweeping) toastLayer.invalidate();   // not for the Info page's own moves: it has its layer
        heroMoving |= topMoving | cardsMoving | wideMoving | slideMoving | menuMoving;
        boolean drawerItemsMoving = step(drawerFocus, dt);
        boolean watchMoving = step(watchFocus, dt) | watchScroll.step(dt);
        boolean peekMoving = peek.step(dt);
        boolean gridMoving = step(gridFocus, dt) | scroll.step(dt) | step(resultFocus, dt) | fieldFocus.step(dt) | micFocus.step(dt) | clearFocus.step(dt) | kindFocus.step(dt) | langFocus.step(dt) | genreFocus.step(dt) | step(recentFocus, dt) | sScroll.step(dt) | resultsLit.step(dt) | (searchOpen && sRunning);
        boolean drawerMoving = drawer.step(dt);
        boolean sheetMoving = sheet.step(dt);
        boolean toastFading = tickToast(up);
        boolean heroFading = tickHeroFade(up);
        boolean bgFading = tickBackgroundFade(up);
        boolean nightMoving = tickNight(up);

        if (drawerMoving || sheetMoving || peekMoving || motionDirty) updateMotion();
        // Opening and closing the drawer only moves the cached layers: redrawing the glass on every frame made the TV
        // drop frames (measured: ~50 ms of GPU per frame). The app tiles have no glass; the top buttons fade out as
        // they rise; the drawer is drawn resting in place; the glass shelf is redrawn once the drawer stops, so the
        // glass shows the background where it ended up.
        // Only the sky follows a background fade on every frame. The glass over it (top buttons, shelf, drawer, Watching)
        // and the title's colour follow in FADE_STEPS steps and at its end: all of them redrawn on each frame cost
        // 67 ms a frame on a TCL Google TV (15 frames a second for the fade's 0.8 s; measured 2026-12-21).
        boolean glassFading = false;
        if (bgFading) {
            int step = bgFadeAt == 0 ? FADE_STEPS : (int) (fadeEase(bgFadeAt, up) * FADE_STEPS);   // bgFadeAt 0: it just ended, the last redraw
            glassFading = step != fadeStep;
            fadeStep = step;
        } else {
            fadeStep = -1;
        }
        if (tilesMoving || tilesDirty) tiles.invalidate();
        if (statusMoving || statusDirty || glassFading) status.invalidate();
        if (heroMoving || heroDirty || heroFading || (glassFading && picksOn())) heroLayer.invalidate();   // the title takes the background's color as it fades in
        if (drawerItemsMoving || drawerDirty || glassFading) drawerLayer.invalidate();
        if (watchMoving || watchDirty || glassFading) watchLayer.invalidate();
        if (gridMoving || gridDirty || searchDirty) sheetLayer.invalidate();
        if (glassFading && panelApart) panelLayer.invalidate();
        if (drawerMoving || peekMoving || bgFading) sky.invalidate();
        if (glassFading || (drawerWasMoving && !drawerMoving) || (peekWasMoving && !peekMoving)) platter.invalidate();
        drawerWasMoving = drawerMoving;
        peekWasMoving = peekMoving;
        tilesDirty = statusDirty = heroDirty = drawerDirty = gridDirty = searchDirty = motionDirty = watchDirty = false;
        if (updateClock()) {
            layoutStatus();
            status.invalidate();
            if (hero != null && hero.clock) {
                refreshHero(false);
                heroLayer.invalidate();
            }
            heroLayer.invalidate();   // the clock line after the title (or, without picks, the big clock)
        }

        // Busy: something is moving, or the sheet or the drawer is open.
        boolean busy = tilesMoving || statusMoving || heroMoving || drawerItemsMoving || gridMoving || drawerMoving
                || sheetMoving || toastFading || heroFading || bgFading || nightMoving || sheetOpen || searchOpen || sheet.value > 0.001f
                || drawerOpen || drawer.value > 0.001f || toast != null || !toasts.isEmpty() || menuOpen || menu.value > 0.001f
                || infoOpen || info.value > 0.001f || dlOpen || dl.value > 0.001f || qOpen || q.value > 0.001f || qMenu.value > 0.001f || nOpen || n.value > 0.001f || fOpen || fp.value > 0.001f || shimmering || peekMoving || watchMoving || peekOpen || peek.value > 0.001f;
        if (gap > 0) movingFrames++;
        if (gap > SLOW_FRAME_MS) {
            slowFrames++;
            worstFrame = Math.max(worstFrame, gap);
            slowWhat |= (bgFading ? 1 : 0) | (heroMoving ? 2 : 0) | (tilesMoving ? 4 : 0) | (drawerMoving || peekMoving ? 8 : 0)
                    | (sheetOpen || searchOpen ? 16 : 0) | (menuOpen || infoOpen ? 32 : 0) | (watchMoving ? 64 : 0);
        }
        if (slowFrames > 0 && (!busy || slowFrames >= 60)) reportSlowFrames();
        else if (!busy) movingFrames = 0;
        idle = !busy;
        if (busy) Choreographer.getInstance().postFrameCallback(this);
        else Choreographer.getInstance().postFrameCallbackDelayed(this, 1000);
    }

    private static final long SLOW_FRAME_MS = 25, SLOW_KEY_MS = 24;
    private static final String[] SLOW_NAMES = {"background fade", "cards", "shelf", "drawer", "sheet", "menu", "continue watching"};

    /** The log says when the screen didn't keep up and with what, so a "it feels slow" has a cause to read. */
    private void reportSlowFrames() {
        StringBuilder what = new StringBuilder();
        for (int i = 0; i < SLOW_NAMES.length; i++) if ((slowWhat & 1 << i) != 0) what.append(what.length() > 0 ? ", " : "").append(SLOW_NAMES[i]);
        AppLog.w("slow frames: " + slowFrames + " of " + movingFrames + ", worst " + worstFrame + " ms" + (what.length() > 0 ? " (" + what + ")" : ""));
        slowFrames = slowWhat = movingFrames = 0;
        worstFrame = 0;
    }

    /** The Info page and the layer over it (menu, panels, toasts). A panel's own changes only need `toastLayer`. */
    private void invalidateOverlays() {
        infoBgLayer.invalidate();
        infoLayer.invalidate();
        epLayer.invalidate();
        toastLayer.invalidate();
    }

    private void wake() {
        if (!running || !idle) return;
        idle = false;
        lastNanos = 0;
        Choreographer.getInstance().removeFrameCallback(this);
        Choreographer.getInstance().postFrameCallback(this);
    }

    private static boolean step(Spring[] springs, float dt) {
        boolean moving = false;
        for (Spring s : springs) moving |= s.step(dt);
        return moving;
    }

    /** Drawer and sheet: the layers' positions and opacity (without redrawing their content). */
    private void updateMotion() {
        float d = drawer.value, dc = Ui.clamp(d), s = Ui.clamp(sheet.value), p = peek.value, pc = Ui.clamp(p);
        float home = 1 - s, top = home * (1 - smoothstep(0, 0.32f, dc));
        float shift = SHIFT * k;
        float lift = -(d * shift + p * W_LIFT * k);   // the row's lift and the drawer's add up while one gives way to the other
        show(heroLayer, top, lift);
        show(status, top, lift);
        show(platter, home, lift);
        show(tiles, home, lift);
        float da = home * smoothstep(0.1f, 0.6f, dc);
        drawerLayer.setTranslationY((1 - d) * shift);
        drawerLayer.setAlpha(da);
        drawerLayer.setVisibility(da > 0.002f ? VISIBLE : INVISIBLE);
        // The row rides with the shelf (resting below the screen) and fades out as the drawer takes its place.
        float wa = home * pc * (1 - smoothstep(0, 0.5f, dc));
        watchLayer.setTranslationY(lift + W_LIFT * k);
        watchLayer.setAlpha(wa);
        watchLayer.setVisibility(wa > 0.002f ? VISIBLE : INVISIBLE);
        sheetLayer.setVisibility(s > 0.001f || sheetOpen || searchOpen ? VISIBLE : INVISIBLE);
        if (homeUnder) for (View v : underInfo) v.setVisibility(INVISIBLE);
        sheetLayer.setAlpha(s);
        float scale = 1.04f - 0.04f * s;
        sheetLayer.setScaleX(scale);
        sheetLayer.setScaleY(scale);
    }

    /**
     * While the drawer slides, the focus in the drawer, the hero and the capsule jumps instead of animating: the shelf's
     * focus alone is cheap over the sliding sky (10 ms a frame on a Realtek TCL), but a redraw of the drawer's cards or
     * of the hero on top of it took 35 to 45 ms of GPU there (most frames dropped when a key came during the slide).
     */
    private void settleWhileSliding() {
        if (drawer.settled()) return;
        if (settle(drawerFocus)) drawerDirty = true;
        if (settle(cardFocus) | settle(topFocus)) heroDirty = statusDirty = true;
        if (settle(statusFocus)) statusDirty = true;
        if (!heroFocus.settled()) {
            heroFocus.snap(heroFocus.target);
            heroDirty = true;
        }
    }

    private static boolean settle(Spring[] springs) {
        boolean moved = false;
        for (Spring s : springs) {
            if (s.settled()) continue;
            s.snap(s.target);
            moved = true;
        }
        return moved;
    }

    private static void show(View v, float alpha, float translationY) {
        v.setAlpha(alpha);
        v.setTranslationY(translationY);
        v.setVisibility(alpha > 0.002f ? VISIBLE : INVISIBLE);
    }

    private boolean updateClock() {
        long now = System.currentTimeMillis();
        long minute = now / 60_000;
        if (minute == clockMinute || clockPaint == null) return false;
        clockMinute = minute;
        clockText = Ui.clock(now);
        dateText = Ui.date(now);
        HomeData.Weather wx = data.weather;   // the line after the title: made here, once a minute, not while drawing
        boolean temp = !Double.isNaN(wx.temp) && Prefs.weather();
        lineSymbol = temp ? Symbols.weather(wx.code, wx.isDay) : null;
        lineTemp = temp ? HomeData.degrees(wx.temp) : "";
        // With AM/PM (the big clock leaves it out), unless the TV keeps a 24-hour clock.
        boolean h24 = android.text.format.DateFormat.is24HourFormat(getContext());
        lineClock = h24 ? clockText : Ui.datePattern("format|h:mm a").format(now);
        lineDate = Ui.datePattern("format|EEE, MMM d").format(now);   // "Mon, Dec 7": short, the tabs are just under it
        lineWidest = h24 ? Ui.clock(WIDEST_AT) : Ui.datePattern("format|h:mm a").format(WIDEST_AT);
        lineClockW = 0;   // measured at the next draw
        return true;
    }

    private void updatePalette() {
        HomeData.Weather wx = data.weather;
        Shaders.sky(scene.palette, System.currentTimeMillis(), wx.sunrise, wx.sunset);
        scene.applyPalette();
    }

    // MARK: - Recommendations: hero and background

    private Recs.Pick currentPick() {
        return picks.isEmpty() ? null : picks.get(Math.min(pickIndex, picks.size() - 1));
    }

    /** This hour's picks: the cards and the background image (called when Recs notifies and every 15 s). */
    private void updatePicks() {
        if (labelPaint == null) return;
        updateCards();
    }

    private static boolean samePicks(List<Recs.Pick> a, List<Recs.Pick> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!Recs.key(a.get(i)).equals(Recs.key(b.get(i)))) return false;
        return true;
    }

    /**
     * Rebuilds the hero. With `animate`, a different title slides in while the previous one slides out; details that
     * arrive later (genre, runtime) just appear.
     */
    private void refreshHero(boolean animate) {
        Hero next = makeHero();
        if (next.sameText(hero) && hero.dots == next.dots && hero.dot == next.dot && hero.button == next.button) return;
        boolean other = hero != null && (hero.clock != next.clock || !hero.title.equals(next.title));
        if (animate && other) {
            heroFrom = hero;
            heroFadeAt = SystemClock.uptimeMillis();
        }
        boolean layoutChanged = hero == null || hero.clock != next.clock;
        hero = next;
        heroDirty = true;
        if (layoutChanged) layoutStatus();
    }

    private Hero makeHero() {
        Hero h = new Hero();
        Recs.Pick p = currentPick();
        if (p == null) {
            h.clock = true;
            h.label = Ui.date(System.currentTimeMillis()).toUpperCase(Ui.locale());
            return h;
        }
        h.label = Recs.periodLabel();
        h.title = p.title == null ? "" : p.title;
        h.meta = p.meta == null ? "" : p.meta;
        h.button = p.pkg != null;
        h.dots = picks.size();
        h.dot = pickIndex;
        h.titleLayout = StaticLayout.Builder.obtain(h.title, 0, h.title.length(), titlePaint, Math.max(1, Math.round(HERO_TITLE_W * k)))
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(0, 0.94f)
                .setIncludePad(false)
                .build();
        return h;
    }

    /** ←/→ on the hero: the next (or previous) of this hour's picks. */
    private boolean browse(int dir) {
        if (picks.size() < 2) return false;
        int next = (pickIndex + dir + picks.size()) % picks.size();
        pickIndex = next;
        heroSlide = dir;
        refreshHero(true);
        Backdrop b = recs.backdrop(currentPick());
        if (b != null) showBackdrop(b);
        spoken.focusMoved();
        return true;
    }

    /** Swaps the background with a cross-fade (from one image to another, from the gradient to an image, or back). */
    private void showBackdrop(Backdrop b) {
        if (b == bgTo) return;
        long up = SystemClock.uptimeMillis();
        // In the middle of another swap, start from whichever is more visible.
        if (bgFadeAt == 0 || fadeEase(bgFadeAt, up) >= 0.5f) bgFrom = bgTo;
        bgTo = b;
        bgFadeAt = up;
        fadeStep = -1;   // a new fade: the glass and the title start again from its first step
        nightPair = false;
        if (b == null || glassOf(b) == null) return;
        if (bgFrom == null || glassOf(bgFrom) == null) {
            scene.setFrost(frostOf(b));
            scene.setGlassImage(glassOf(b));
        } else {
            scene.setGlassImages(glassOf(bgFrom), glassOf(b));
        }
    }

    /** What the glass shows: the photo lightened (by day), darkened (at night) or blended in between. */
    private int[] glassOf(Backdrop b) {
        if (b.nightGlass() == null || night <= 0.001f) return b.lightGlass();
        if (night >= 0.999f) return b.nightGlass();
        // During the transition, the blend (only for the current background; a photo fading in uses the nearer side).
        if (b != bgTo) return night < 0.5f ? b.lightGlass() : b.nightGlass();
        int[] day = b.lightGlass(), dark = b.nightGlass();
        for (int i = 0; i < glassNight.length; i++) glassNight[i] = mix(day[i], dark[i], night);
        return glassNight;
    }

    /** No photo: the glass reads the background's own gray (not Scene's default aurora, which isn't on screen). */
    private void neutralGlass() {
        if (!scene.shaded()) {   // Android 8 to 12: a gray image would be one more full-area pass for the flat look
            scene.clearFrost();
            scene.clearGlass();
            nightPair = false;
            return;
        }
        int color = blend(0xFFEBEBF0, 0xFF141416, night);
        java.util.Arrays.fill(neutralFrostPx, color);
        java.util.Arrays.fill(neutralGlassPx, color);
        scene.setFrost(neutralFrostPx);
        scene.setGlassImage(neutralGlassPx);
        nightPair = false;
    }

    /** What the frosted glass shows (drawer, toasts): the blurred photo, darkened at night. */
    private int[] frostOf(Backdrop b) {
        if (b.nightFrost() == null || night <= 0.001f) return b.frost;
        if (night >= 0.999f) return b.nightFrost();
        if (b != bgTo) return night < 0.5f ? b.frost : b.nightFrost();
        int[] dark = b.nightFrost();
        for (int i = 0; i < frostNight.length; i++) frostNight[i] = mix(b.frost[i], dark[i], night);
        return frostNight;
    }

    // MARK: - Night look

    /** Day or night right now (from the sun at your location); `animate`: with the transition. */
    private void checkNight(boolean animate) {
        boolean want = data.isNight(System.currentTimeMillis());
        if (want == nightTarget) return;
        nightTarget = want;
        if (animate && running) {
            nightFrom = night;
            nightAt = SystemClock.uptimeMillis();
        } else {
            night = want ? 1 : 0;
            nightAt = 0;
            nightChanged();
        }
    }

    /** Advances the day ⇄ night transition; true while it runs. */
    private boolean tickNight(long up) {
        if (nightAt == 0) return false;
        float t = Ui.clamp((up - nightAt) / NIGHT_MS), to = nightTarget ? 1 : 0;
        night = nightFrom + (to - nightFrom) * t * t * (3 - 2 * t);
        if (t >= 1) {
            night = to;
            nightAt = 0;
        }
        nightChanged();
        return true;
    }

    /** Redraws for the current night value (the glass now reads the lightened, blended or darkened photo). */
    private void nightChanged() {
        if (bgFadeAt == 0 && bgTo != null && bgTo.lightGlass() != null) {
            scene.setFrost(frostOf(bgTo));
            if (nightAt != 0 && bgTo.nightGlass() != null) {
                if (!nightPair) {
                    scene.setGlassImages(bgTo.lightGlass(), bgTo.nightGlass());
                    nightPair = true;
                }
                scene.setGlassMix(night);
            } else {
                scene.setGlassImage(glassOf(bgTo));
                nightPair = false;
            }
        } else if (bgFadeAt == 0 && bgTo == null) {
            neutralGlass();
        }
        heroDirty = statusDirty = tilesDirty = drawerDirty = true;
        sky.invalidate();
        platter.invalidate();
    }

    /** How dark it is: 0 = day, 1 = night (in between during the transition). */
    private float dark() {
        return night;
    }

    /** The day color or the night color, depending on the night value (blended during the transition). */
    private int tone(int onLight, int onDark) {
        return blend(onLight, onDark, dark());
    }

    private float tone(float onLight, float onDark) {
        return onLight + (onDark - onLight) * dark();
    }

    /** Text colors for the current night value (dark by day, white at night). */
    private void applyTone() {
        lTitle.setColor(tone(L_INK, WHITE));
        lTab.setColor(tone(L_DIM, 0xFF8E8E93));
        lTabOn.setColor(tone(L_INK, WHITE));
        lCardTitle.setColor(tone(L_INK, WHITE));
        lCardMeta.setColor(tone(L_DIM, 0xFF98989D));
        lQuote.setColor(tone(L_FAINT, 0xB8FFFFFF));
        lTip.setColor(tone(L_INK, WHITE));
        lDate.setColor(tone(L_DIM, 0xFF98989D));
        lClock.setColor(tone(L_INK, WHITE));
        lWeather.setColor(tone(L_DIM, 0xFF98989D));
        lClockQuote.setColor(tone(L_DIM, 0xFF98989D));
        staleQuote.setColor(tone(L_FAINT, 0x99FFFFFF));
    }

    private boolean tickBackgroundFade(long up) {
        if (bgFadeAt == 0) return false;
        float e = fadeEase(bgFadeAt, up);
        if (bgTo != null && bgFrom != null && glassOf(bgFrom) != null && glassOf(bgTo) != null) {
            if (drawerLayer.getVisibility() == VISIBLE || toast != null) {
                int[] from = frostOf(bgFrom), to = frostOf(bgTo);
                for (int i = 0; i < frostMix.length; i++) frostMix[i] = mix(from[i], to[i], e);
                scene.setFrost(frostMix);
            }
            scene.setGlassMix(e);
        }
        if (e >= 1) {
            bgFadeAt = 0;
            bgFrom = null;
            if (bgTo == null) {
                neutralGlass();
            } else {
                scene.setFrost(frostOf(bgTo));
                if (glassOf(bgTo) != null) scene.setGlassImage(glassOf(bgTo));
            }
        }
        return true;
    }

    private boolean tickHeroFade(long up) {
        if (heroFadeAt == 0) return false;
        if (fadeEase(heroFadeAt, up) >= 1) {
            heroFadeAt = 0;
            heroFrom = null;
        }
        return true;
    }

    private float fadeEase(long start, long up) {
        return fadeEase(start, up, FADE_MS);
    }

    private static float fadeEase(long start, long up, float duration) {
        float t = Ui.clamp((up - start) / duration);
        return t * t * (3 - 2 * t);
    }

    private static int mix(int a, int b, float f) {
        int r = Math.round(((a >> 16) & 255) * (1 - f) + ((b >> 16) & 255) * f);
        int g = Math.round(((a >> 8) & 255) * (1 - f) + ((b >> 8) & 255) * f);
        int bl = Math.round((a & 255) * (1 - f) + (b & 255) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    // MARK: - Background

    private void drawSky(Canvas c) {
        drawLightSky(c);
    }

    /** Blends a color on top (the drawer's veil) as part of drawing the image, without another layer. */
    private android.graphics.ColorFilter veil(float amount, int color) {
        if (amount <= 0.002f) return null;
        amount = Math.round(amount * 255) / 255f;
        if (amount == veilAmount && color == veilColor) return veilFilter;
        veilAmount = amount;
        veilColor = color;
        float keep = 1 - amount;
        return veilFilter = new android.graphics.ColorMatrixColorFilter(new float[] {
            keep, 0, 0, 0, ((color >> 16) & 255) * amount,
            0, keep, 0, 0, ((color >> 8) & 255) * amount,
            0, 0, keep, 0, (color & 255) * amount,
            0, 0, 0, 1, 0});
    }

    private void drawImage(Canvas c, Bitmap image, float alpha) {
        if (image == null || alpha <= 0.004f) return;
        imagePaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawBitmap(image, null, screen, imagePaint);
    }

    // MARK: - Hero

    private static void text(Canvas c, String s, float x, float y, Paint p, int color, float alpha) {
        if (s == null || s.isEmpty()) return;
        p.setColor(Ui.alpha(color, alpha));
        c.drawText(s, x, y, p);
    }

    // MARK: - Corner capsule: time and weather (when the hero shows a recommendation) and icon-only buttons

    /** Live TV, the inputs with a device on, All Apps and Settings. */
    private static List<HomeApps.Item> statusList(Context c) {
        List<HomeApps.Item> list = new ArrayList<>();
        list.addAll(HomeApps.shortcuts(c));
        list.add(HomeApps.settings());
        return list;
    }

    private void setStatusItems(List<HomeApps.Item> list) {
        boolean same = list.size() == statusItems.size();
        for (int i = 0; same && i < list.size(); i++) same = list.get(i).key.equals(statusItems.get(i).key);
        String focusedKey = statusIndex < statusItems.size() ? statusItems.get(statusIndex).key : null;
        statusItems = list;
        if (!same || statusFocus.length != list.size()) {
            statusFocus = new Spring[list.size()];
            statusRects = new RectF[list.size()];
            int index = Math.min(statusIndex, Math.max(0, list.size() - 1));
            for (int i = 0; i < statusFocus.length; i++) {
                statusFocus[i] = new Spring(0.26f, 0.85f, 0);
                statusRects[i] = new RectF();
                if (list.get(i).key.equals(focusedKey)) index = i;   // a device came on: keep focus on the same button
            }
            statusIndex = index;
            if (zone == Z_STATUS && list.isEmpty()) zone = Z_SHELF;
            aim(statusFocus, zone == Z_STATUS ? statusIndex : -1, true);   // only the capsule's springs
            statusDirty = true;
        }
        layoutStatus();
    }

    private boolean showInfo() {
        return hero != null && !hero.clock;
    }

    private void layoutStatus() {
        if (capsuleText == null) return;
        int n = statusItems.size();
        float b = BUTTON * k, gap = 4 * k, pad = 6 * k;
        float info = 0;
        if (showInfo()) {
            info = 26 * k + capsuleText.measureText(clockText);
            HomeData.Weather wx = data.weather;
            if (!Double.isNaN(wx.temp) && Prefs.weather()) {
                info += 22 * k + Symbols.width(getContext(), Symbols.weather(wx.code, wx.isDay), 24 * k) + 8 * k
                        + capsuleText.measureText(HomeData.degrees(wx.temp));
            }
            info += 22 * k;
        }
        capsuleInfoW = info;
        float buttons = n * b + Math.max(0, n - 1) * gap;
        float right = CONTENT_R * k, top = CAPSULE_TOP * k;
        float left = right - pad - buttons - (info > 0 ? info + 12 * k : pad);
        capsuleRect.set(left, top, right, top + CAPSULE_H * k);
        float x = right - pad - buttons, cy = capsuleRect.centerY();
        for (int i = 0; i < n; i++) {
            statusRects[i].set(x, cy - b / 2, x + b, cy + b / 2);
            x += b + gap;
        }
        statusDirty = true;
    }

    // MARK: - Quotes and shelf

    private void setShelf(List<HomeApps.Item> list) {
        wake();
        cancelReorder(true);    // the list changed under the move (an app installed or removed)
        tileShaders = new LinearGradient[0];
        boolean same = list.size() == shelf.size();
        for (int i = 0; same && i < list.size(); i++) same = list.get(i).key.equals(shelf.get(i).key);
        shelf = list;
        if (!same || tileFocus.length != list.size()) {
            tileFocus = new Spring[list.size()];
            tileSlide = new Spring[list.size()];
            tileRects = new RectF[list.size()];
            for (int i = 0; i < tileFocus.length; i++) {
                tileFocus[i] = new Spring(0.34f, 0.74f, 0);
                tileSlide[i] = new Spring(0.32f, 0.86f, 0);
                tileRects[i] = new RectF();
            }
            shelfIndex = Math.min(shelfIndex, Math.max(0, list.size() - 1));
            retarget(true);
            layoutShelf();
        }
        tilesDirty = true;
        platter.invalidate();
    }

    private void layoutShelf() {
        int n = Math.min(shelf.size(), shelfVisible);
        float pad = SHELF_PAD * k, gap = TILE_GAP * k;
        float full = (CONTENT_R - MARGIN) * k;
        // Tiles in the TV banners' own 16:9, so an app's art is never stretched; never taller than L_TILE_H. The glass
        // keeps its bottom edge, so with more apps it only gets lower.
        float tw = Math.min(L_TILE_H * 16f / 9 * k, (full - Math.max(0, n - 1) * gap) / Math.max(1, n));
        float th = tw * 9f / 16;
        float width = n * tw + Math.max(0, n - 1) * gap, left = (w - width) / 2f;
        float top = (L_PLATTER_TOP + L_TILE_H) * k - th;
        platterRect.set(left - pad, top, left + width + pad, top + th + 2 * pad);
        snap(platterRect);
        shelfFirst = Math.max(0, Math.min(shelfFirst, shelf.size() - n));
        float x = left - shelfFirst * (tw + gap), y = top + pad;
        for (int i = 0; i < shelf.size(); i++) {
            tileRects[i].set(x, y, x + tw, y + th);
            snap(tileRects[i]);
            x += tw + gap;
        }
        crispLogos.clear();
    }

    /** Scrolls the shelf, one app at a time, so the focused app is shown: the tiles slide there (unless `snap`). */
    private void revealShelf(boolean snap) {
        int n = Math.min(shelf.size(), shelfVisible);
        int first = Math.max(0, Math.min(Math.max(shelfFirst, shelfIndex - n + 1), Math.min(shelfIndex, shelf.size() - n)));
        if (first == shelfFirst || tileRects.length == 0) return;
        float dx = (shelfFirst - first) * (tileRects[0].width() + TILE_GAP * k);
        for (int i = 0; i < tileRects.length; i++) {
            tileRects[i].offset(dx, 0);
            if (!snap && i < tileSlide.length) tileSlide[i].value -= dx;
        }
        shelfFirst = first;
        tilesDirty = true;
        if (snap) return;
        reorderAnim = true;   // the same slides as moving an app
        wake();
    }

    /** Shelf layer: the glass bar and its shadow (it only changes with the background). */
    private void drawPlatter(Canvas c) {
        if (shelf.isEmpty()) return;
        float radius = (TILE_RADIUS + SHELF_PAD) * k;
        tmp.set(platterRect);
        tmp.offset(0, 18 * k);
        shadow.setColor(tone(0x1F000000, 0x52000000));
        shadows.draw(c, tmp, radius, SHADOW_BLUR * k, shadow);
        // White glass by day; smoked glass at night.
        scene.liquid(c, platterRect, radius, tone(0xFFFFFFFF, SMOKE), tone(0.42f, 0.12f), tone(0.03f, 0.08f),
                tone(30, 34) * k, tone(22, 28) * k, tone(0.65f, 0.95f), 1);
    }

    /** The quotes row's text and sizes, for one set of coins, prices and text size. */
    private final class Quotes {
        final int[] coins;
        final double[] prices;
        final float size, cap, halfCap;
        final String[] values;
        final float[] glyphs, widths;

        Quotes(int[] coins, double[] all, Paint text) {
            this.coins = coins;
            size = text.getTextSize();
            cap = Ui.cap(text);
            halfCap = Ui.halfCap(text);
            int n = coins.length;
            prices = new double[n];
            values = new String[n];
            glyphs = new float[n];
            widths = new float[n];
            for (int i = 0; i < n; i++) {
                prices[i] = all[coins[i]];
                values[i] = HomeData.compact(prices[i]);
                glyphs[i] = Glyphs.width(getContext(), HomeData.COINS[coins[i]], cap);
                widths[i] = text.measureText(values[i]);
            }
        }

        boolean matches(int[] now, double[] all, float textSize) {
            if (now != coins || textSize != size) return false;
            for (int i = 0; i < coins.length; i++) if (Double.compare(all[coins[i]], prices[i]) != 0) return false;
            return true;
        }
    }

    private Quotes quotes;

    /** Coin logo + price in the configured currency, in a row at the right end of the tab bar. */
    private void drawQuotes(Canvas c) {
        boolean clock = !picksOn();
        // At the right margin, under the round buttons: the shelf's glass is narrower and centred with few apps.
        float right = CONTENT_R * k;
        applyTone();
        Paint text = clock ? lClockQuote : lQuote;
        // The corner buttons' names appear in this row: the quotes fade out while one of them has focus.
        float fade = 1;
        for (int i = TABS; i < TABS + lightButtons.size() && !clock; i++) fade = Math.min(fade, 1 - Ui.clamp(topFocus[i].value));
        if (fade <= 0.01f) return;
        int textColor = text.getColor();
        text.setColor(Ui.alpha(textColor, fade));
        // One read of the list, so n always matches the coins drawn below.
        int[] coins = HomeData.active();
        int n = coins.length;
        if (n == 0) { text.setColor(textColor); return; }
        // Measured once per set of prices: this row is redrawn on every frame of the cards' focus animation, and
        // measuring text there cost ~3 ms a frame on a Mi Box 3.
        Quotes q = quotes;
        if (q == null || !q.matches(coins, data.prices, text.getTextSize())) {
            q = quotes = new Quotes(coins, data.prices, text);
        }
        // On the tab row, at the right.
        float base = clock ? L_QUOTES_BASE * k : (L_TABBAR_TOP + L_TABBAR_H / 2) * k + q.halfCap;
        float cap = q.cap, gap = (clock ? 8 : 6) * k, spacing = (clock ? 32 : 24) * k;
        float total = spacing * (n - 1);
        for (int i = 0; i < n; i++) total += q.glyphs[i] + gap + q.widths[i];
        float x = clock ? MARGIN * k : right - total;
        if (!clock && x < lastTabRight + 24 * k) {
            text.setColor(textColor);
            return;
        }
        int coinColor = clock ? text.getColor() : Ui.alpha(tone(0xB38E8E93, 0x8CFFFFFF), fade);
        for (int i = 0; i < n; i++) {
            Glyphs.coin(getContext(), c, HomeData.COINS[coins[i]], x + q.glyphs[i] / 2, base - cap / 2, cap, coinColor);
            x += q.glyphs[i] + gap;
            c.drawText(q.values[i], x, base, text);
            x += q.widths[i] + spacing;
        }
        text.setColor(textColor);
        String stale = HomeData.staleness(data.pricesAt, 5 * 60_000L);
        if (stale.isEmpty()) return;
        if (clock) c.drawText(stale, x - spacing + 24 * k + staleQuote.measureText(stale), base, staleQuote);
        else c.drawText(stale, right - total - 24 * k, base, staleQuote);
    }

    private void drawTiles(Canvas c) {
        // The focused one last: it grows over its neighbors without being covered by them.
        int top = -1;
        float most = 0.02f;
        for (int i = 0; i < shelf.size(); i++) {
            if (tileFocus[i].value > most) {
                most = tileFocus[i].value;
                top = i;
            }
        }
        if (liftIndex >= 0 && liftIndex < shelf.size() && moveLift.value > 0.02f) top = liftIndex;
        int last = Math.min(shelf.size(), shelfFirst + shelfVisible);
        // Scrolling, tiles slide in and out through the glass's sides (only those that show any part are drawn). Only
        // then: on a shelf that fits, the clip would cut the end tiles' shadows in a straight line.
        boolean scrolls = shelf.size() > shelfVisible;
        if (scrolls) {
            c.save();
            c.clipRect(platterRect.left, 0, platterRect.right, h);
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < shelf.size(); i++) {
                if ((pass == 0) == (i == top)) continue;
                float slid = i < tileSlide.length ? tileSlide[i].value : 0;
                if (tileRects[i].right + slid <= platterRect.left || tileRects[i].left + slid >= platterRect.right) continue;
                // Moving apps: the tile slides from where it was and the lifted one wiggles (only then: no extra work
                // otherwise).
                float dx = i < tileSlide.length ? tileSlide[i].value : 0;
                float angle = i == liftIndex ? wiggle * moveLift.value : 0;
                if (dx == 0 && angle == 0) {
                    drawShelfTile(c, i);
                    continue;
                }
                c.save();
                c.translate(dx, 0);
                c.rotate(angle, tileRects[i].centerX(), tileRects[i].centerY());
                drawShelfTile(c, i);
                c.restore();
            }
        }
        if (scrolls) c.restore();
        // More apps than fit: a small arrow inside the glass's edge on each side that has more, where no tile reaches
        // even focused (inside the screen's safe area).
        float cy = platterRect.centerY(), size = 28 * k, inset = 14 * k;
        int ink = tone(0x99000000, 0xCCFFFFFF);
        if (last < shelf.size()) Symbols.draw(getContext(), c, "chevron_right", platterRect.right - inset, cy, size, ink);
        if (shelfFirst > 0) {
            c.save();
            c.scale(-1, 1, platterRect.left + inset, cy);
            Symbols.draw(getContext(), c, "chevron_right", platterRect.left + inset, cy, size, ink);
            c.restore();
        }
    }

    /**
     * App icon like the ones in the tvOS 27 Dock: the brand color edge to edge (a soft gradient) with the logo.
     * Focused: it grows 20% from the center, with a deep shadow (it "rises" toward the viewer) and a subtle glow at the
     * top. No border and no reflection, as Apple does it.
     */
    private void drawShelfTile(Canvas c, int i) {
        HomeApps.Item it = shelf.get(i);
        // Lifted to be moved: a little bigger than focused, with a deeper shadow.
        float l = i == liftIndex ? Math.max(0, moveLift.value) : 0;
        float f = tileFocus[i].value, fc = Ui.clamp(f), s = 1 + FOCUS_GROW * f + LIFT_GROW * l;
        RectF base = tileRects[i];
        float bw = base.width(), bh = base.height(), r0 = TILE_RADIUS * k;
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - bw * s / 2, cy - bh * s / 2, cx + bw * s / 2, cy + bh * s / 2);
        float r = r0 * s;
        // Shadow at the resting icon size, enlarged by the transform (so the blur stays cached): short at rest, deep
        // and lower when focused.
        c.save();
        c.translate(cx, cy);
        c.scale(s, s);
        tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
        tmp.offset(0, (4 + 14 * f + 6 * l) * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, tone(0.14f, 0.3f) + tone(0.18f, 0.3f) * fc + 0.14f * Ui.clamp(l)));
        shadows.draw(c, tmp, r0, DEEP_BLUR * k, shadowDeep);
        c.restore();
        int[] style = TILE_STYLE.get(it.key);
        if (it.logo != null && style != null) {
            if (tileShaders.length != shelf.size() || tileShaderH != bh) {
                tileShaders = new LinearGradient[shelf.size()];
                tileShaderH = bh;
                tileGlow = new LinearGradient(0, -bh / 2, 0, 0, 0x14FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            }
            if (tileShaders[i] == null) {
                tileShaders[i] = new LinearGradient(0, -bh / 2, 0, bh / 2, style[0], style[1], Shader.TileMode.CLAMP);
            }
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            tileFill.setShader(tileShaders[i]);
            tileFill.setAlpha(255);
            c.drawRoundRect(tmp, r0, r0, tileFill);
            if (fc > 0.01f) {
                tileFill.setShader(tileGlow);
                tileFill.setAlpha(Math.round(255 * fc));
                c.drawRoundRect(tmp, r0, r0, tileFill);
                tileFill.setAlpha(255);
            }
            tileFill.setShader(null);
            c.restore();
            drawLogo(c, it, cell, s, style[2]);
        } else if (it.logo != null) {
            tileFill.setShader(null);
            tileFill.setColor(0xFF161618);
            c.drawRoundRect(cell, r, r, tileFill);
            drawLogo(c, it, cell, s, 0);
        } else {
            if (it.tile != null) roundImage(c, it.tile, it.tileShader, cell, r);
        }
        drawFocusRing(c, cell, r, fc);
    }

    /**
     * `image` stretched over `cell`, with corners of radius `r`: the shader of an anti-aliased rounded rectangle. A
     * clipPath there isn't anti-aliased on some GPUs (stair-stepped corners on a MediaTek TV), and on Android 8 to 11 it
     * cost a mask on every frame of a focus animation (measured on a Mi Box 3: most of a 49 ms frame). `shader` is the
     * image's own, made with it (HomeApps.Item, Backdrop) and dropped with it; the canvas does the scaling, so drawing
     * changes nothing in it and allocates nothing.
     */
    private void roundImage(Canvas c, Bitmap image, BitmapShader shader, RectF cell, float r) {
        float sx = cell.width() / image.getWidth(), sy = cell.height() / image.getHeight();
        c.save();
        c.translate(cell.left, cell.top);
        c.scale(sx, sy);
        imageFill.setShader(shader);
        c.drawRoundRect(0, 0, image.getWidth(), image.getHeight(), r / sx, r / sy, imageFill);
        imageFill.setShader(null);
        c.restore();
    }

    /** Like roundImage, but keeps the image's proportions and crops it to the cell (centered): a card of any width. */
    private void roundImageCover(Canvas c, Bitmap image, BitmapShader shader, RectF cell, float r) {
        float s = Math.max(cell.width() / image.getWidth(), cell.height() / image.getHeight());
        shaderMatrix.setScale(s, s);
        shaderMatrix.postTranslate(cell.left - (image.getWidth() * s - cell.width()) / 2,
                cell.top - (image.getHeight() * s - cell.height()) / 2);
        shader.setLocalMatrix(shaderMatrix);
        imageFill.setShader(shader);
        c.drawRoundRect(cell, r, r, imageFill);
        imageFill.setShader(null);
        shader.setLocalMatrix(null);
    }

    /**
     * Logo at its "optical" size (all with the same amount of ink, plus each one's own adjustment, never past 80% × 62%
     * of the tile), centered and already filtered down to the focused tile size and to the resting one: focused or at
     * rest it is drawn pixel for pixel, without resampling (on a 720p UI, shrinking at draw time made it look jagged).
     */
    private void drawLogo(Canvas c, HomeApps.Item it, RectF box, float s, int mode) {
        boolean rest = s < 1 + FOCUS_GROW / 2;
        Bitmap logo = crispLogo(it, mode == 2 && it.logoDark != null, rest);
        if (logo == null) return;
        float scale = rest ? s : s / (1 + FOCUS_GROW);
        float dw = logo.getWidth() * scale, dh = logo.getHeight() * scale;
        float left = box.centerX() - dw / 2, top = box.centerY() - dh / 2;
        if (rest ? Math.abs(scale - 1) < 0.002f : scale > 0.998f) {
            left = Math.round(left);
            top = Math.round(top);
        }
        tmp.set(left, top, left + dw, top + dh);
        bitmapPaint.setColorFilter(mode == 1 ? whiteLogo : null);
        c.drawBitmap(logo, null, tmp, bitmapPaint);
        bitmapPaint.setColorFilter(null);
    }

    private Bitmap crispLogo(HomeApps.Item it, boolean dark, boolean rest) {
        Bitmap src = dark ? it.logoDark : it.logo;
        if (tileRects.length == 0) return src;
        String key = it.key + "@" + System.identityHashCode(src) + "@" + Math.round(tileRects[0].width()) + (rest ? "@rest" : "");
        Bitmap cached = crispLogos.get(key);
        if (cached != null) return cached;
        float bw = tileRects[0].width() * (1 + FOCUS_GROW), bh = tileRects[0].height() * (1 + FOCUS_GROW);
        float lw = src.getWidth(), lh = src.getHeight();
        float scale = (float) Math.sqrt(bw * bh * 0.085f / (lw * lh * Math.max(0.08f, it.logoInk))) * it.logoScale;
        scale = Math.min(scale, Math.min(bw * 0.76f / lw, bh * 0.58f / lh));
        if (rest) scale /= 1 + FOCUS_GROW;
        Bitmap out = Ui.downscale(src, Math.round(lw * scale), Math.round(lh * scale));
        crispLogos.put(key, out);
        return out;
    }

    // MARK: - Bottom drawer

    private static List<HomeApps.Item> drawerList(Context c) {
        List<HomeApps.Item> list = HomeApps.allInputs(c);
        list.addAll(HomeApps.drawerShortcuts(c));
        return list;
    }

    private void setDrawerItems(List<HomeApps.Item> list) {
        int inputs = 0;
        while (inputs < list.size() && (list.get(inputs).kind == HomeApps.INPUT || list.get(inputs).kind == HomeApps.LIVE_TV)) inputs++;
        boolean same = list.size() == drawerItems.size();
        for (int i = 0; same && i < list.size(); i++) {
            same = list.get(i).key.equals(drawerItems.get(i).key) && list.get(i).connected == drawerItems.get(i).connected
                    && String.valueOf(list.get(i).label).equals(String.valueOf(drawerItems.get(i).label));   // "HDMI 1" -> "PlayStation 5"
        }
        drawerItems = list;
        drawerInputs = inputs;
        if (drawerFocus.length != list.size()) {
            drawerFocus = new Spring[list.size()];
            drawerRects = new RectF[list.size()];
            for (int i = 0; i < drawerFocus.length; i++) {
                drawerFocus[i] = new Spring(0.28f, 0.85f, 0);
                drawerRects[i] = new RectF();
            }
            drawerIndex = Math.min(drawerIndex, Math.max(0, list.size() - 1));
            retarget(true);
        }
        layoutDrawer();
        if (!same) drawerDirty = true;
    }

    private void layoutDrawer() {
        int n = drawerItems.size();
        float left = MARGIN * k, right = CONTENT_R * k;
        float gap = 18 * k, groupGap = 56 * k;
        int groups = drawerInputs > 0 && drawerInputs < n ? 2 : 1;
        float tw = Math.min(230 * k, (right - left - Math.max(0, n - groups) * gap - (groups - 1) * groupGap) / Math.max(1, n));
        float x = left, top = ROW_TOP * k;
        for (int i = 0; i < n; i++) {
            if (i == drawerInputs && i > 0) x += groupGap - gap;
            drawerRects[i].set(x, top, x + tw, top + ROW_H * k);
            snap(drawerRects[i]);
            x += tw + gap;
        }
        float cardsTop = CARDS_TOP * k, split = left + (right - left) * 0.585f;
        boolean wx = DRAWER_WEATHER, qt = Prefs.quotes() && HomeData.active().length > 0;
        // A card that is off gives its room to the other one.
        weatherCard.set(left, cardsTop, qt ? split - 16 * k : right, cardsTop + CARDS_H * k);
        quotesCard.set(wx ? split + 16 * k : left, cardsTop, right, cardsTop + CARDS_H * k);
        snap(weatherCard);
        snap(quotesCard);
        // The symbols at their sizes at rest and focused: drawing them never scales one.
        for (HomeApps.Item it : drawerItems) {
            Symbols.warm(getContext(), it.symbol, 34 * k);
            Symbols.warm(getContext(), it.symbol, 34 * k * 1.07f);
        }
        Symbols.warmWeather(getContext(), 52 * k);
        Symbols.warmWeather(getContext(), 30 * k);
        Symbols.warm(getContext(), "sunrise", 22 * k);
        Symbols.warm(getContext(), "sunset", 22 * k);
        drawerDirty = true;
    }

    private void openDrawer() {
        if (drawerItems.isEmpty()) return;
        drawerOpen = true;
        drawer.target = 1;
        float x = zone == Z_WATCH && watchIndex < watchRects.length ? watchRects[watchIndex].centerX() + watchScroll.value
                : shelf.isEmpty() ? w / 2f : tileRects[shelfIndex].centerX();
        peekOpen = false;   // the row gives way to the drawer
        peek.target = 0;
        for (Spring f : watchFocus) f.snap(0);
        zone = Z_DRAWER;
        drawerIndex = nearest(drawerRects, x);
        for (int i = 0; i < drawerFocus.length; i++) drawerFocus[i].snap(i == drawerIndex ? 1 : 0);
        drawerDirty = true;
    }

    private void closeDrawer() {
        drawerOpen = false;
        drawer.target = 0;
        zone = Z_SHELF;
        for (Spring f : drawerFocus) f.snap(0);   // the drawer goes away: its focus doesn't need to animate
        if (!shelf.isEmpty() && !appHeld && drawerIndex < drawerRects.length) shelfIndex = nearest(tileRects, drawerRects[drawerIndex].centerX());
    }

    /** Color for the drawer's text and symbols: dark by day, white at night. */
    private int drawerInk(float alpha) {
        return Ui.alpha(tone(L_INK, 0xFFFFFFFF), alpha);
    }

    /** Glass for a drawer card or button: white by day, smoked at night (both during the transition). */
    private void drawerGlass(Canvas c, RectF r, float radius, float lightTint, int shadowColor, float drop) {
        float dk = dark();
        if (dk < 0.999f) {
            tmp.set(r);
            tmp.offset(0, drop);
            shadow.setColor(Ui.alpha(shadowColor, 1 - dk));
            shadows.draw(c, tmp, radius, SHADOW_BLUR * k, shadow);
            scene.glass(c, r, radius, 0xFFFFFFFF, lightTint, 0, 0, 0.02f, 1, 1 - dk);
        }
        if (dk > 0.001f) scene.glass(c, r, radius, SMOKE, 0.4f, 0, 0, 0.02f, 1, dk);
    }

    private void drawerCard(Canvas c, RectF r) {
        drawerGlass(c, r, 30 * k, 0.72f, 0x1A000000, 10 * k);
    }

    private void drawDrawer(Canvas c) {
        if (drawerItems.isEmpty()) return;
        rowTitle.setColor(tone(L_DIM, 0xB3FFFFFF));
        cardTitle.setColor(tone(L_DIM, 0xB3FFFFFF));
        cardText.setColor(drawerInk(0.95f));
        cardDim.setColor(tone(L_DIM, 0xADFFFFFF));
        cardDimRight.setColor(tone(L_FAINT, 0x99FFFFFF));
        bigTemp.setColor(drawerInk(1));
        hourPaint.setColor(tone(L_DIM, 0xADFFFFFF));
        hourTemp.setColor(drawerInk(0.95f));
        pricePaint.setColor(drawerInk(0.95f));
        float titleBase = ROW_TITLE * k;
        if (drawerInputs > 0) c.drawText(Ui.tr("Inputs"), drawerRects[0].left + 4 * k, titleBase, rowTitle);
        if (drawerInputs < drawerItems.size()) c.drawText(Ui.tr("Shortcuts"), drawerRects[drawerInputs].left + 4 * k, titleBase, rowTitle);
        int top = -1;
        for (int i = 0; i < drawerItems.size(); i++) if (drawerFocus[i].value > 0.02f && (top < 0 || drawerFocus[i].value > drawerFocus[top].value)) top = i;
        for (int i = 0; i < drawerItems.size(); i++) if (i != top) drawDrawerTile(c, i);
        if (top >= 0) drawDrawerTile(c, top);
        if (DRAWER_WEATHER) drawWeatherCard(c, weatherCard);
        if (Prefs.quotes() && HomeData.active().length > 0) drawQuotesCard(c, quotesCard);
    }

    /** Square drawer button: symbol and name; an input with no device is dimmed. Focused: white, with dark text. */
    private void drawDrawerTile(Canvas c, int i) {
        HomeApps.Item it = drawerItems.get(i);
        float f = Ui.clamp(drawerFocus[i].value), s = 1 + 0.07f * f;
        RectF base = drawerRects[i];
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = 20 * k * s;
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 12 * k * f);
            shadow.setColor(Ui.alpha(0xFF000000, 0.45f * f));
            shadows.draw(c, tmp, r, SHADOW_BLUR * k, shadow);
        }
        if (f < 0.99f) drawerGlass(c, cell, r, 0.7f, 0x14000000, 6 * k);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(WHITE, f));
            c.drawRoundRect(cell, r, r, fill);
        }
        boolean off = it.kind == HomeApps.INPUT && !it.connected;
        int ink = blend(tone(off ? 0xFF8E8E93 : L_INK, off ? 0x6BFFFFFF : 0xF2FFFFFF), INK, f);
        Symbols.draw(getContext(), c, it.symbol, cx, cell.top + cell.height() * 0.4f, 34 * k * s, ink);
        drawerLabel.setColor(ink);
        drawerLabel.setTextSize(23 * k * s);
        float room = cell.width() - 16 * k, wide = drawerLabel.measureText(it.label);
        // A long name ("Home Settings", an input you renamed) shrinks a little before it gets cut.
        if (wide > room) drawerLabel.setTextSize(Math.max(18 * k * s, 23 * k * s * room / wide));
        fitPaint.set(drawerLabel);
        String label = TextUtils.ellipsize(it.label, fitPaint, room, TextUtils.TruncateAt.END).toString();
        c.drawText(label, cx, cell.top + cell.height() * 0.8f, drawerLabel);
        drawerLabel.setTextSize(23 * k);
        drawFocusRing(c, cell, r, f);
    }

    /** Weather for your location: now (large), the next 6 hours, and sunrise and sunset. */
    private void drawWeatherCard(Canvas c, RectF r) {
        drawerCard(c, r);
        if (!homeLayers) weatherSnapshot.draw(c, r, drawerCardsKey(), cc -> drawWeather(cc, r));
        else drawWeather(c, r);
    }

    private void drawWeather(Canvas c, RectF r) {
        refreshDrawerText();
        float x = r.left + 34 * k;
        c.drawText(weatherTitle, x, r.top + 54 * k, cardTitle);
        HomeData.Weather wx = textWeather;
        if (Double.isNaN(wx.temp)) {
            c.drawText(Ui.tr("No weather data right now."), x, r.top + 120 * k, cardDim);
            return;
        }
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(getContext(), symbol, 52 * k);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, r.top + 132 * k, 52 * k, drawerInk(0.95f));
        c.drawText(nowTemp, x + sw + 18 * k - Ui.leftBearing(bigTemp, nowTemp), r.top + 170 * k, bigTemp);
        c.drawText(HomeData.condition(wx.code, wx.isDay), x, r.top + 220 * k, cardText);
        c.drawText(highLow, x, r.top + 258 * k, cardDim);
        float split = r.left + 392 * k;
        fill.setShader(null);
        fill.setColor(tone(0x1A000000, 0x24FFFFFF));
        c.drawRoundRect(split - k, r.top + 34 * k, split + k, r.bottom - 34 * k, k, k, fill);
        float hx = split + 30 * k, hw = (r.right - 30 * k - hx) / 6;
        for (int i = 0; i < wx.hours.size() && i < 6; i++) {
            float hc = hx + hw * (i + 0.5f);
            c.drawText(hourText[i], hc, r.top + 96 * k, hourPaint);
            Symbols.draw(getContext(), c, Symbols.weather(wx.hourCode.get(i), wx.hourDay.get(i)), hc, r.top + 142 * k, 30 * k, drawerInk(0.9f));
            c.drawText(hourTempText[i], hc, r.top + 196 * k, hourTemp);
        }
        float sx = hx, base = r.top + 258 * k;
        if (wx.sunrise != 0) sx = sunItem(c, "sunrise", sunriseText, sx, base) + 36 * k;
        if (wx.sunset != 0) sunItem(c, "sunset", sunsetText, sx, base);
    }

    private void refreshDrawerText() {
        HomeData.Weather wx = data.weather;
        boolean settings = Prefs.version != textPrefs || !Ui.language.equals(textLanguage);
        textPrefs = Prefs.version;
        textLanguage = Ui.language;
        if (wx != textWeather || settings) {
            textWeather = wx;
            weatherTitle = Prefs.city().isEmpty() ? Ui.tr("Weather") : Prefs.city();
            nowTemp = HomeData.degrees(wx.temp);
            highLow = HomeData.highLow(wx, "   ");
            for (int i = 0; i < wx.hours.size() && i < 6; i++) {
                hourText[i] = HomeData.hour(wx.hours.get(i));
                hourTempText[i] = HomeData.degrees(wx.hourTemp.get(i));
            }
            sunriseText = Ui.trf("Sunrise {time}", "time", Ui.time(wx.sunrise));
            sunsetText = Ui.trf("Sunset {time}", "time", Ui.time(wx.sunset));
        }
        long minute = System.currentTimeMillis() / 60_000;
        if (data.pricesAt != textPricesAt || minute != textMinute || settings) {
            textPricesAt = data.pricesAt;
            textMinute = minute;
            String stale = HomeData.staleness(data.pricesAt, 5 * 60_000L);
            staleText = stale.isEmpty() ? Ui.tr("24h change") : Ui.trf("quotes|{ago}", "ago", stale);
            for (int i = 0; i < HomeData.COINS.length; i++) {
                priceText[i] = HomeData.brl(data.prices[i]);
                changeText[i] = HomeData.change(data.changes[i]);
            }
        }
    }

    private float sunItem(Canvas c, String symbol, String label, float x, float base) {
        float size = 22 * k, sw = Symbols.width(getContext(), symbol, size);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(cardDim), size, tone(L_DIM, 0xB3FFFFFF));
        c.drawText(label, x + sw + 10 * k, base, cardDim);
        return x + sw + 10 * k + cardDim.measureText(label);
    }

    /** Prices in the configured currency with the 24 h change (green/red, like Apple's Stocks app). */
    private void drawQuotesCard(Canvas c, RectF r) {
        drawerCard(c, r);
        if (!homeLayers) quotesSnapshot.draw(c, r, drawerCardsKey(), cc -> drawPrices(cc, r));
        else drawPrices(c, r);
    }

    /**
     * What the drawer cards show depends on: the data, the settings, the language, day or night, and the minute (the
     * sunrise and sunset, "12 min ago").
     */
    private String drawerCardsKey() {
        return data.weatherAt + "|" + data.pricesAt + "|" + Prefs.version + "|" + Ui.language + "|"
                + Float.floatToIntBits(dark()) + "|" + System.currentTimeMillis() / 60_000;
    }

    /**
     * Android 8 to 11: a drawer card's content (its text and symbols, not its glass) kept as a bitmap. The drawer is
     * redrawn on every frame of its focus animation, and laying that text out again took ~15 ms a frame on a Mi Box 3.
     */
    private static final class Snapshot {
        private Bitmap bitmap;
        private String key = "";

        void draw(Canvas c, RectF r, String key, Consumer<Canvas> content) {
            int left = Math.round(r.left), top = Math.round(r.top);
            int w = Math.max(1, Math.round(r.right) - left), h = Math.max(1, Math.round(r.bottom) - top);
            if (bitmap == null || bitmap.getWidth() != w || bitmap.getHeight() != h) {
                bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                this.key = "";
            }
            if (!key.equals(this.key)) {
                bitmap.eraseColor(0);
                Canvas cc = new Canvas(bitmap);
                cc.translate(-left, -top);
                content.accept(cc);
                this.key = key;
            }
            c.drawBitmap(bitmap, left, top, null);
        }
    }

    private final Snapshot weatherSnapshot = new Snapshot(), quotesSnapshot = new Snapshot();

    private void drawPrices(Canvas c, RectF r) {
        float x = r.left + 34 * k, right = r.right - 34 * k;
        refreshDrawerText();
        c.drawText(Ui.tr("Crypto"), x, r.top + 54 * k, cardTitle);
        c.drawText(staleText, right, r.top + 54 * k, cardDimRight);
        float cap = Ui.cap(cardText);
        int[] coins = HomeData.active();
        for (int j = 0; j < coins.length; j++) {
            int i = coins[j];
            float base = r.top + (110 + 52 * j) * k, mid = base - cap / 2;
            float gw = Glyphs.width(getContext(), HomeData.COINS[i], cap);
            Glyphs.coin(getContext(), c, HomeData.COINS[i], x + 14 * k, mid, cap, tone(L_DIM, 0xCCFFFFFF));
            c.drawText(HomeData.coinName(i), x + Math.max(gw, 28 * k) / 2 + 30 * k, base, cardText);
            c.drawText(priceText[i], right - 128 * k, base, pricePaint);
            double change = data.changes[i];
            if (Double.isNaN(change)) continue;
            int color = change >= 0 ? tone(0xFF248A3D, UP_COLOR) : tone(0xFFD70015, DOWN_COLOR);
            tmp.set(right - 108 * k, mid - 17 * k, right, mid + 17 * k);
            fill.setShader(null);
            fill.setColor(Ui.alpha(color, 0.2f));
            c.drawRoundRect(tmp, 17 * k, 17 * k, fill);
            changePaint.setColor(color);
            c.drawText(changeText[i], tmp.centerX(), mid + Ui.halfCap(changePaint), changePaint);
        }
    }

    // MARK: - Focus

    /** Sets the springs' targets from the current focus (snap: no animation). */
    private void retarget(boolean snap) {
        revealShelf(snap);
        // Only the group whose focus changed is redrawn (moving along the shelf doesn't redraw the hero or capsule).
        boolean tilesChanged = aim(tileFocus, !covered() && zone == Z_SHELF ? shelfIndex : -1, snap);
        boolean statusChanged = aim(statusFocus, !covered() && zone == Z_STATUS ? statusIndex : -1, snap);
        boolean drawerChanged = aim(drawerFocus, !covered() && zone == Z_DRAWER ? drawerIndex : -1, snap);
        if (zone == Z_WATCH) revealWatch(snap);
        boolean watchChanged = aim(watchFocus, !covered() && zone == Z_WATCH ? watchIndex : -1, snap);
        boolean heroChanged = heroFocus.target != (!covered() && zone == Z_HERO ? 1 : 0);
        heroFocus.target = !covered() && zone == Z_HERO ? 1 : 0;
        if (snap) heroFocus.snap(heroFocus.target);
        boolean topChanged = aim(topFocus, !covered() && zone == Z_TOP ? topIndex : -1, snap);
        if (zone == Z_CARDS && !cards.isEmpty() && slotOf(cardIndex) >= visible()) cardIndex = cardAt(visible() - 1);   // never a focus past the window
        heroChanged |= aim(cardFocus, !covered() && zone == Z_CARDS ? slotOf(cardIndex) : -1, snap) | topChanged;
        if (!covered() && zone == Z_CARDS && cardIndex < cards.size()) {
            featured = slotOf(cardIndex);
            if (featuredCard != cardIndex) {
                featuredCard = cardIndex;
                // The background follows the card the focus rests on, not every card it passes: each swap is a
                // full-screen fade that redraws the glass on every frame, and one per key press made the row feel late.
                handler.removeCallbacks(followCard);
                if (snap) showFeaturedBackdrop();
                else handler.postDelayed(followCard, FOLLOW_MS);
            }
        }
        featured = Math.max(0, Math.min(featured, Math.max(0, visible() - 1)));   // one card is always the wide one
        if (aim(cardWide, featured, snap)) heroChanged = true;
        if (snap) layoutCards();
        statusChanged |= topChanged;
        tilesDirty |= snap || tilesChanged;
        statusDirty |= snap || statusChanged;
        heroDirty |= snap || heroChanged;
        drawerDirty |= snap || drawerChanged;
        watchDirty |= snap || watchChanged;
        spoken.focusMoved();
    }

    // The Wi-Fi top button says whether the TV is on a Wi-Fi network: asked when the home screen comes up and when a network comes or goes.
    private android.net.ConnectivityManager connectivity() {
        return (android.net.ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private final Runnable checkWifi = () -> {
        boolean on = false;
        try {
            android.net.ConnectivityManager cm = connectivity();
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                on |= nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI);
            }
        } catch (RuntimeException e) {
            AppLog.w("wifi button: " + e);
        }
        if (on == HomeApps.wifiOn) return;
        HomeApps.wifiOn = on;
        setLightButtons(HomeApps.topButtons());
        wake();
    };

    private final android.net.ConnectivityManager.NetworkCallback wifiCallback = new android.net.ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(android.net.Network network) { later(); }
        @Override public void onLost(android.net.Network network) { later(); }
        private void later() {
            handler.removeCallbacks(checkWifi);
            handler.postDelayed(checkWifi, 300);
        }
    };

    private static final long FOLLOW_MS = 350;
    private final Runnable followCard = () -> {
        if (!running) return;
        showFeaturedBackdrop();
        if (zone == Z_CARDS && cardIndex < cards.size() && stremioOnTv()) StremioStreams.prefetch(cards.get(cardIndex));
        wake();
    };

    /** All Apps or the Search page is over the home screen: nothing under them holds the focus. */
    private boolean covered() {
        return sheetOpen || searchOpen;
    }

    /** Aims a group's springs (only `focused` at 1); returns true if any target changed. */
    private static boolean aim(Spring[] springs, int focused, boolean snap) {
        boolean changed = false;
        for (int i = 0; i < springs.length; i++) {
            float target = i == focused ? 1 : 0;
            changed |= springs[i].target != target;
            springs[i].target = target;
            if (snap) springs[i].snap(target);
        }
        return changed;
    }

    // MARK: - "All Apps" sheet

    private void setOthers(List<HomeApps.Item> list) {
        others = list;
        gridFocus = new Spring[list.size()];
        for (int i = 0; i < gridFocus.length; i++) gridFocus[i] = new Spring(0.3f, 0.82f, 0);
        gridLabels = null;
        gridIndex = Math.min(gridIndex, Math.max(0, list.size() - 1));
        retargetGrid(true);
        gridDirty = true;
    }

    private void openSheet() {
        sheetIsSearch = false;   // the layer last drew the search page: back to the grid
        sheetOpen = true;
        gridIndex = 0;
        scroll.snap(0);
        retargetGrid(true);
        retarget(false);
        sheet.target = 1;
        gridDirty = true;
    }

    private void closeSheet() {
        sheetOpen = false;
        sheet.target = 0;
        retarget(false);
        if (shelfEdited) {     // the grid was kept as it was while open: apps that went to the shelf leave it now
            shelfEdited = false;
            reload();
        }
    }

    private void retargetGrid(boolean snap) {
        for (int i = 0; i < gridFocus.length; i++) {
            gridFocus[i].target = sheetOpen && i == gridIndex ? 1 : 0;
            if (snap) gridFocus[i].snap(gridFocus[i].target);
        }
        int rows = Math.max(1, (others.size() + COLUMNS - 1) / COLUMNS);
        int visible = Math.min(rows, VISIBLE_ROWS);
        int r = gridIndex / COLUMNS;
        float target = scroll.target;
        if (r < target) target = r;
        else if (r > target + visible - 1) target = r - visible + 1;
        scroll.target = Math.max(0, Math.min(rows - visible, target));
        if (snap) scroll.snap(scroll.target);
        spoken.focusMoved();
    }

    private void drawSheet(Canvas c) {
        c.drawColor(0xA8000000);
        float shift = scroll.value * GRID_ROW * k;
        c.drawText(Ui.tr("All Apps"), w / 2f, 124 * k - shift, sheetTitle);
        int n = others.size();
        if (gridLabels == null || gridLabels.length != n) {
            gridLabels = new String[n];
            for (int i = 0; i < n; i++) {
                gridLabels[i] = TextUtils.ellipsize(others.get(i).label, gridLabel, (GRID_W - 10) * k, TextUtils.TruncateAt.END).toString();
            }
        }
        float gridWidth = COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP;
        float left = (1920 - gridWidth) / 2 * k;
        float gridTop = GRID_TOP * k;
        for (int i = 0; i < n; i++) {
            int r = i / COLUMNS, col = i % COLUMNS;
            float y = gridTop + r * GRID_ROW * k - shift;
            if (y > h || y + GRID_ROW * k < 0) continue;
            float x = left + col * (GRID_W + GRID_GAP) * k;
            gridCell.set(x, y, x + GRID_W * k, y + GRID_H * k);
            float f = gridFocus[i].value;
            drawCard(c, others.get(i), gridCell, GRID_RADIUS * k, f, 0.08f);
            if (sheetOpen && i == gridIndex) focusedCell.set(cell);
            gridLabel.setColor(blend(0x99FFFFFF, 0xFFFFFFFF, Ui.clamp(f)));
            c.drawText(gridLabels[i], gridCell.centerX(), gridCell.bottom + (40 + 6 * f) * k, gridLabel);
        }
    }

    /** 16:9 sheet card. Focused (the shelf's subtle focus): it grows, with a shadow, a soft sheen and a thin border. */
    private void drawCard(Canvas c, HomeApps.Item it, RectF base, float radius, float f, float grow) {
        drawCard(c, it.tile, it.tileShader, base, radius, f, grow);
    }

    /** The same card from a picture (null: a plain dark card). Leaves the grown rectangle in `cell`. */
    private void drawCard(Canvas c, Bitmap tile, BitmapShader tileShader, RectF base, float radius, float f, float grow) {
        float s = 1 + grow * f;
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = radius * s;
        float fc = Ui.clamp(f);
        if (f > 0.01f) liftShadow(c, cell, r, fc, fc, 0.8f);   // only the focused one: All Apps rests flat
        if (tile != null) {
            roundImage(c, tile, tileShader, cell, r);
        } else {
            fill.setShader(null);
            fill.setColor(0xFF2C2C2E);
            c.drawRoundRect(cell, r, r, fill);
        }
        if (f > 0.01f) {
            float bh = base.height();
            if (cardSheen == null || cardSheenH != bh) {
                cardSheen = new LinearGradient(0, -bh / 2, 0, 0, 0x1AFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                cardSheenH = bh;
            }
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-base.width() / 2, -bh / 2, base.width() / 2, bh / 2);
            sheen.setShader(cardSheen);
            sheen.setAlpha(Math.round(255 * fc));
            c.drawRoundRect(tmp, radius, radius, sheen);
            sheen.setAlpha(255);
            c.restore();
        }
        if (fc < 0.99f) {
            veil.setColor(Ui.alpha(0xFF000000, 0.08f * (1 - fc)));
            c.drawRoundRect(cell, r, r, veil);
        }
        border.setColor(0x14FFFFFF);
        c.drawRoundRect(cell, r, r, border);
        drawFocusRing(c, cell, r, fc);
    }

    // MARK: - Toasts

    void showToast(String text, int kind) {
        showToast(text, kind, null);
    }

    void showToast(String text, int kind, String symbol) {
        long up = SystemClock.uptimeMillis();
        Object[] last = toasts.peekLast();
        if (last != null ? text.equals(last[0]) : toast != null && text.equals(toastText)) {   // said again: once, for its full time
            if (last == null && up - toastAt > 350) toastAt = up - 350;
            wake();
            return;
        }
        if (toast != null) toastAt = Math.min(toastAt, up - TOAST_MS + 1500);   // the one on screen makes way: a row of notices doesn't take 6 s each
        toasts.add(new Object[] {text, kind, symbol});
        announceForAccessibility(text);
        wake();
    }

    /** Advances the toast queue; returns true while a toast fades in or out (animation). */
    private boolean tickToast(long up) {
        if (toast != null && up - toastAt > TOAST_MS) {
            toast = toastLine = null;
            toastLayer.invalidate();
            heroLayer.invalidate();
        }
        if (toast == null && toastPaint != null) {
            Object[] next = toasts.poll();
            if (next != null) {
                toastText = (String) next[0];
                toast = layout(toastText);
                toastLine = lineLayout(toastText);
                toastKind = (Integer) next[1];
                toastSymbol = next[2] != null ? (String) next[2] : NOTE_SYMBOL[toastKind];
                toastAt = up;
                heroLayer.invalidate();
            }
        }
        if (toast == null) return false;
        if (toastOnLine != noticeOnLine()) {   // a page opened or closed under it: it moves, and leaves no copy where it was
            toastOnLine = !toastOnLine;
            toastLayer.invalidate();
            heroLayer.invalidate();
        }
        long age = up - toastAt;
        boolean fading = age < 350 || age > TOAST_MS - 450;
        if (fading) {
            toastLayer.invalidate();
            if (noticeOnLine()) heroLayer.invalidate();   // the notice and the clock line cross-fade there
        }
        return fading;
    }

    /** The notice takes the clock line's place on the home screen; over a page that hides the line, a pill top right. */
    private boolean noticeOnLine() {
        return picksOn() && !covered() && !infoOpen && !menuOpen && toastLine != null;   // a menu dims the line (Turn off's covers it)
    }

    private float toastAlpha() {
        float age = (SystemClock.uptimeMillis() - toastAt) / 1000f;
        return Math.min(Ui.clamp(age / 0.3f), Ui.clamp((TOAST_MS / 1000f - age) / 0.4f));
    }

    /** The notice on the clock line: as wide as the room between the title and the buttons, in two smaller lines if it's long. */
    private StaticLayout lineLayout(String text) {
        linePaints();
        float room = lineLimit() - lineLeft() - 50 * k;
        if (room < 200 * k) return null;
        noteLine.setTextSize(32 * k);
        TextPaint paint = noteLine;
        if (Layout.getDesiredWidth(text, paint) > room) {   // long: smaller, on two lines
            paint = new TextPaint(noteLine);
            paint.setTextSize(25 * k);
        }
        int width = (int) Math.min(room, Math.ceil(Layout.getDesiredWidth(text, paint)) + 12 * k);   // the dimmed detail is set in another weight
        return StaticLayout.Builder.obtain(dimDetail(text), 0, text.length(), paint, Math.max(1, width))
                .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0, 1.05f).setIncludePad(false).build();
    }

    /** "Apps closed · 232 MB freed": what happened bright, the detail after the first " · " dimmer (it still fades with the paint). */
    private static CharSequence dimDetail(String text) {
        int at = text.indexOf(" \u00b7 ");
        if (at <= 0 || text.length() - at - 3 <= 5) return text;   // a short one ("Watched · 8/10") is the point: bright
        android.text.SpannableString s = new android.text.SpannableString(text);
        s.setSpan(new android.text.style.CharacterStyle() {
            @Override public void updateDrawState(TextPaint tp) {
                tp.setAlpha(Math.round(tp.getAlpha() * 0.62f));
                tp.setTypeface(Ui.medium);
            }
        }, at, text.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private void drawToast(Canvas c) {
        if (toast == null || noticeOnLine()) return;
        float age = (SystemClock.uptimeMillis() - toastAt) / 1000f;
        float a = Math.min(Ui.clamp(age / 0.3f), Ui.clamp((TOAST_MS / 1000f - age) / 0.4f));
        if (a <= 0) return;
        String sym = toastSymbol;
        float padX = 28 * k, padY = 18 * k, icon = 26 * k, iconW = Symbols.width(getContext(), sym, icon);
        float tw = toast.getWidth() + iconW + 16 * k, th = toast.getHeight();
        boolean home = picksOn() && !covered() && !infoOpen && !menuOpen && !lightButtons.isEmpty();   // no room on the clock line: under the top buttons, not over them
        // The home screen: top right, under the buttons (the focus is mostly on the apps below). The Info page and the
        // panels: bottom right, clear of their titles and Clear all. Search: top right, above its field and the keyboard.
        boolean low = !searchOpen && (infoOpen || qOpen || nOpen || dlOpen);
        float toastTop = low ? h - 64 * k - th - 2 * padY + (1 - a) * 16 * k
                : (home ? topRects[TABS].bottom + 18 * k : (searchOpen ? 16 : 64) * k) - (1 - a) * 16 * k, right = w - MARGIN * k;
        tmp.set(right - tw - 2 * padX, toastTop, right, toastTop + th + 2 * padY);
        int save = c.saveLayerAlpha(tmp.left - 4, tmp.top - 4, tmp.right + 4, tmp.bottom + 4, Math.round(255 * a));
        scene.glass(c, tmp, Math.min(tmp.height() / 2, 32 * k), SMOKE, 0.55f, 0, 0, 0.02f, 1);
        Symbols.draw(getContext(), c, sym, tmp.left + padX + iconW / 2, tmp.centerY(), icon, NOTE_COLOR[toastKind]);
        c.translate(tmp.left + padX + iconW + 16 * k, tmp.top + padY);
        toast.draw(c);
        c.restoreToCount(save);
    }

    private StaticLayout layout(String text) {
        int max = Math.round(960 * k);   // on one line whenever it can: a second one would reach the Search page's field
        int width = (int) Math.min(max, Math.ceil(Layout.getDesiredWidth(text, toastPaint)));
        return StaticLayout.Builder.obtain(dimDetail(text), 0, text.length(), toastPaint, Math.max(1, width))
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
    }

    /** New notices from the main process (mode switches, the check after the TV boots): those from the last 24 h. */
    private void checkNotices() {
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            try {
                JSONArray list = HomeMode.state(c).optJSONArray("notices");
                long seen = ui.getLong("seenNotice", 0), newest = seen;
                long now = System.currentTimeMillis(), cutoff = now - 24 * 3600_000L;
                final List<String> fresh = new ArrayList<>();
                final List<String[]> due = dueReminders();
                final List<NewEpisodes.Notice> aired = series.notices();
                due.removeIf(d -> !Kids.may(d[0]));
                aired.removeIf(e -> !Kids.may("tv:" + e.show));
                final String update;
                if (Kids.on()) {
                    update = "";
                } else {
                    Updates.check(c);
                    update = Updates.untold(c);
                }
                if (!update.isEmpty()) fresh.add(Ui.trf("Free My TV {version} is out", "version", update));
                for (String[] d : due) fresh.add(Ui.trf("Out now: {title}", "title", d[1]));
                for (int i = list == null ? -1 : list.length() - 1; i >= 0; i--) {   // the list comes newest first
                    JSONObject o = list.optJSONObject(i);
                    if (o == null) continue;
                    long at = o.optLong("at");
                    if (at <= seen || at < cutoff) continue;
                    fresh.add(o.optString("text"));
                    newest = Math.max(newest, at);
                }
                if (newest > seen) ui.edit().putLong("seenNotice", newest).apply();
                if (!Kids.on() && Recs.hasKey(c) && ui.getLong("profileNoticeAt", 0) <= cutoff && !ProfileStore.file(c).exists()) {
                    String notice = Account.token(c) == null
                            ? Ui.tr("Picks aren't personal yet: no TMDB account on the TV (Free My TV → Connected Services)")
                            : Account.tokenRefused(c) ? Ui.tr("Picks aren't personal yet: TMDB refused the TV's token (Free My TV → Connected Services)") : "";
                    if (!notice.isEmpty()) {
                        fresh.add(notice);
                        ui.edit().putLong("profileNoticeAt", now).apply();
                    }
                }
                if (!fresh.isEmpty() || !aired.isEmpty()) handler.post(() -> {
                    try {
                        noteEpisodes(aired);
                        for (String[] d : due) note(Inbox.OUT, d[0], d[1]);
                        if (!update.isEmpty()) note(Inbox.UPDATE, "update:" + update, "Free My TV " + update);
                        for (String t : fresh) showToast(t, NOTE_INFO);
                    } catch (Exception e) {
                        AppLog.w("show notices: " + e);
                    }
                });
            } catch (Exception e) {
                AppLog.w("check notices: " + e);
            }
        });
    }

    // MARK: - Lists (in the background, so returning to the home screen isn't delayed)

    private void reload() {
        final Context c = getContext().getApplicationContext();
        // The shelf and All Apps (100 to 500 ms of package queries on a TV) only when they can have changed.
        long up = SystemClock.uptimeMillis();
        refreshTabs();
        final boolean apps = appsStale || Prefs.version != appsVersion || Ui.generation != appsGeneration
                || up - appsAt > APPS_MAX_AGE_MS;
        if (apps) {
            appsStale = false;
            appsVersion = Prefs.version;
            appsGeneration = Ui.generation;
            appsAt = up;
        }
        LOADER.execute(() -> {
            final List<HomeApps.Item> s = apps ? HomeApps.shelf(c, true) : null;
            final List<HomeApps.Item> st = statusList(c);
            final List<HomeApps.Item> d = drawerList(c);
            final List<HomeApps.Item> o = apps ? HomeApps.others(c) : null;
            final List<HomeApps.Item> top = apps ? HomeApps.topButtons() : null;   // they change with Prefs too
            handler.post(() -> {
                if (top != null) setLightButtons(top);
                if (s != null) setShelf(s);
                setStatusItems(st);
                setDrawerItems(d);
                if (o != null && !sheetOpen) setOthers(o);
                else if (o != null) appsStale = true;   // All Apps is open: its list comes next time
            });
        });
    }

    /** Apps installed, removed or updated (also while another app is open): the next reload reads them again. */
    private final LauncherApps.Callback packages = new LauncherApps.Callback() {
        @Override public void onPackageAdded(String pkg, UserHandle user) { appsChanged(); }
        @Override public void onPackageRemoved(String pkg, UserHandle user) { appsChanged(); }
        @Override public void onPackageChanged(String pkg, UserHandle user) { appsChanged(); }
        @Override public void onPackagesAvailable(String[] pkgs, UserHandle user, boolean replacing) { appsChanged(); }
        @Override public void onPackagesUnavailable(String[] pkgs, UserHandle user, boolean replacing) { appsChanged(); }
    };

    private void appsChanged() {
        appsStale = true;
        if (running) reloadSoon();
    }

    // MARK: - Keys: only the arrows, OK and Back (system keys pass through to the system)

    private final Thread uiThread = Thread.currentThread();
    private final java.util.concurrent.ScheduledExecutorService keyWatch = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    /** A key that takes over 300 ms: where it is waiting goes to the log while it waits (and again every 600 ms). */
    private final Runnable keyStuck = () -> {
        StringBuilder s = new StringBuilder("key waiting at");
        StackTraceElement[] at = uiThread.getStackTrace();
        for (int i = 0; i < at.length && i < 18; i++) s.append("\n    ").append(at[i]);
        AppLog.w(s.toString());
    };

    boolean onKey(KeyEvent e) {
        long started = System.nanoTime();
        java.util.concurrent.Future<?> watch = keyWatch.scheduleWithFixedDelay(keyStuck, 300, 600, java.util.concurrent.TimeUnit.MILLISECONDS);
        boolean handled;
        try {
            handled = key(e);
        } finally {
            watch.cancel(false);
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        if (ms > SLOW_KEY_MS) AppLog.w("slow key " + KeyEvent.keyCodeToString(e.getKeyCode()) + (e.getAction() == KeyEvent.ACTION_DOWN ? " down" : " up") + ": " + ms + " ms");
        return handled;
    }

    private boolean key(KeyEvent e) {
        wake();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (reordering) return reorderKey(e, down);
        if (menuOpen) return menuKey(e, down);
        if (dlOpen) return dlKey(e, down);
        if (qOpen) return qKey(e, down);
        if (nOpen) return nKey(e, down);
        if (fOpen) return fKey(e, down);
        if (infoOpen) return infoKey(e, down);
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_SEARCH || code == KeyEvent.KEYCODE_ASSIST || code == KeyEvent.KEYCODE_VOICE_ASSIST) {
            // The remote's Assistant button, where it reaches the app as a key (where it doesn't: RemoteKeys.onWindow).
            // Only on the Search page (the user's ask): anywhere else the button is Google's.
            if (!picksOn() || !searchOpen) return false;
            if (down && e.getRepeatCount() == 0) startVoice();
            return true;
        }
        if (searchOpen) return searchKey(e, down);
        if (down && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            holdArmed = false;      // another key while OK is held: no move mode
            handler.removeCallbacks(holdStart);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) move(-1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) move(1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) move(0, -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) move(0, 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // Opens on release, and only if the press happened here: the release of an OK pressed inside another
                // app opens nothing.
                // Held (~0.5 s) on a shelf app: move mode; on an app in All Apps: on or off the shelf. A timer, since
                // not every remote repeats a held key, or the long-press repeat, whichever comes first; the release
                // after a hold opens nothing.
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okDown = true;
                        okHeld = false;
                        handler.removeCallbacks(holdStart);
                        holdArmed = sheetOpen ? canToggleShelf(gridIndex) : canReorder() || canRateCard() || canRemoveWatch();
                        if (holdArmed) handler.postDelayed(holdStart, HOLD_MS);
                    } else if (okDown && holdArmed && e.isLongPress()) {
                        hold();
                    }
                } else {
                    holdArmed = false;
                    handler.removeCallbacks(holdStart);
                    if (okDown && !okHeld && !e.isCanceled() && spoken.keyClick()) activate();
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) back();
                    backDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    private void back() {
        if (sheetOpen) {
            closeSheet();
        } else if (zone == Z_DRAWER || zone == WIDGETS) {
            closeDrawer();
            retarget(false);
        } else if (zone == Z_WATCH) {
            closeWatch();
            retarget(false);
        } else if (zone != Z_SHELF) {
            zone = Z_SHELF;
            retarget(false);
        } else if (picksOn()) {   // Back on the shelf: up to the tabs (the user's ask: Back twice from a card lands on the tabs)
            zone = Z_TOP;
            topIndex = tab;
            retarget(false);
        } else {
            return;
        }
        click.move();
    }

    private void move(int dx, int dy) {
        if (sheetOpen) {
            moveGrid(dx, dy);
            return;
        }
        if (moveLight(dx, dy)) return;
        switch (zone) {
            case Z_SHELF:
                if (dx != 0) {
                    int next = wrap(shelfIndex, dx, shelf.size());
                    if (next == shelfIndex) return;
                    shelfIndex = next;
                    appHeld = true;
                } else if (dy < 0) {
                    if (hero != null && hero.button) {
                        zone = Z_HERO;
                    } else if (!statusItems.isEmpty()) {
                        zone = Z_STATUS;
                        statusIndex = shelf.isEmpty() ? 0 : nearest(statusRects, tileRects[shelfIndex].centerX());
                    } else {
                        return;
                    }
                } else {
                    if (!watchItems.isEmpty()) openWatch();
                    else if (!drawerItems.isEmpty()) openDrawer();
                    else return;
                }
                break;
            case Z_WATCH:
                if (dx != 0) {
                    int next = wrap(watchIndex, dx, watchItems.size());
                    if (next == watchIndex) return;
                    watchIndex = next;
                } else if (dy < 0) {
                    closeWatch();
                } else {
                    if (drawerItems.isEmpty()) return;
                    openDrawer();
                }
                break;
            case Z_HERO:
                if (dx != 0) {
                    if (!browse(dx)) return;
                } else if (dy < 0) {
                    if (statusItems.isEmpty()) return;
                    zone = Z_STATUS;
                    statusIndex = 0;
                } else {
                    zone = Z_SHELF;
                }
                break;
            case Z_STATUS:
                if (dx != 0) {
                    int next = wrap(statusIndex, dx, statusItems.size());
                    if (next == statusIndex) return;
                    statusIndex = next;
                } else if (dy > 0) {
                    if (hero != null && hero.button) {
                        zone = Z_HERO;
                    } else {
                        zone = Z_SHELF;
                        if (!shelf.isEmpty()) shelfIndex = nearest(tileRects, statusRects[statusIndex].centerX());
                    }
                } else {
                    return;
                }
                break;
            case WIDGETS: {
                List<Integer> on = widgets();
                int at = on.indexOf(widgetIndex);
                if (dy < 0 || at < 0) {
                    zone = Z_DRAWER;
                } else if (dx != 0 && on.size() > 1) {
                    widgetIndex = on.get(wrap(at, dx, on.size()));
                } else {
                    return;
                }
                break;
            }
            default:
                if (dx != 0) {
                    int next = wrap(drawerIndex, dx, drawerItems.size());
                    if (next == drawerIndex) return;
                    drawerIndex = next;
                } else if (dy < 0) {
                    closeDrawer();
                    if (!watchItems.isEmpty()) openWatch();   // up from the drawer: the row again, then the shelf
                } else if (talkBack() && !widgets().isEmpty()) {
                    // Only with TalkBack: the widgets are there to be read, and this is how it gets to them.
                    zone = WIDGETS;
                    widgetIndex = widgets().get(0);
                } else {
                    return;
                }
                break;
        }
        retarget(false);
        click.move();
    }

    private static int nearest(RectF[] rects, float x) {
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        for (int i = 0; i < rects.length; i++) {
            float d = Math.abs(rects[i].centerX() - x);
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }

    private void moveGrid(int dx, int dy) {
        int n = others.size();
        if (n == 0) return;
        int r = gridIndex / COLUMNS, col = gridIndex % COLUMNS;
        int rows = (n + COLUMNS - 1) / COLUMNS;
        int next = gridIndex;
        if (dx != 0) {   // along the row, wrapping at its ends
            int first = r * COLUMNS, last = Math.min(n, first + COLUMNS) - 1;
            next = first + wrap(gridIndex - first, dx, last - first + 1);
        } else {   // down from the last row comes back to the first, up from the first to the last
            next = Math.min(n - 1, wrap(r, dy, rows) * COLUMNS + col);
        }
        if (next == gridIndex) return;
        gridIndex = next;
        retargetGrid(false);
        click.move();
        gridDirty = true;
    }

    private void activate() {
        wake();
        if (reordering) {   // TalkBack's click while moving an app: drop it
            dropReorder();
            return;
        }
        HomeApps.Item it;
        RectF r;
        if (!sheetOpen && zone == WIDGETS) return;   // a widget is only read
        if (searchOpen) {
            searchActivate();
            return;
        }
        if (sheetOpen) {
            if (others.isEmpty()) return;
            it = others.get(gridIndex);
            r = focusedCell;
        } else if (zone == Z_HERO) {   // the title's page: you pick where to watch it (Stremio included), even with one app
            openPick(currentPick(), null);
            return;
        } else if (zone == Z_STATUS) {
            if (statusItems.isEmpty()) return;
            it = statusItems.get(statusIndex);
            r = statusRects[statusIndex];
        } else if (zone == Z_DRAWER) {
            if (drawerItems.isEmpty()) return;
            it = drawerItems.get(drawerIndex);
            r = drawerRects[drawerIndex];
        } else if (zone == Z_TOP) {
            if (topIndex == SEARCH_SLOT) {
                openSearch(true);   // listening at once; Back on the voice screen leaves the page open, to type
                return;
            }
            if (topIndex < TABS) {
                if (topIndex == tab) openFilters(); else selectTab(topIndex);   // OK on the open tab: its filters, and Other picks
                return;
            }
            it = lightButtons.get(topIndex - TABS);
            r = topRects[topIndex];
        } else if (zone == Z_CARDS) {   // the title's page, as on the hero
            openPick(cardIndex < cards.size() ? cards.get(cardIndex) : null, cardRects[slotOf(cardIndex)]);
            return;
        } else if (zone == Z_WATCH) {
            if (watchIndex >= watchItems.size()) return;
            openWatchEntry(watchItems.get(watchIndex), watchRect(watchIndex));
            return;
        } else {
            if (shelf.isEmpty()) return;
            it = shelf.get(shelfIndex);
            r = tileRects[shelfIndex];
        }
        click.open();
        if (it.kind == HomeApps.ALL_APPS) {
            openSheet();
            return;
        }
        if (it.kind == HomeApps.DOWNLOADS) {
            openQueue(0);
            return;
        }
        if (it.kind == HomeApps.NOTICES) {
            openInbox();
            return;
        }
        if (it.kind == HomeApps.CLEAN) {
            showToast(Ui.tr("Closing the apps left open…"), NOTE_INFO, "clean");
            TvCare.clean(getContext(), (text, kind) -> { if (running) showToast(text, kind, kind == NOTE_ERROR ? null : "clean"); });
            return;
        }
        if (it.kind == HomeApps.POWER) {   // sleep first: a stray OK on it costs nothing
            menuActions.clear();
            menuActions.add(TvCare.RESTART);
            menuActions.add(TvCare.SLEEP);
            menuActions.add(TvCare.SHUT_DOWN);
            menuPills = POWER_MENU;
            openMenu(null, r);
            menuIndex = 1;
            aim(menuFocus, menuIndex, false);
            return;
        }
        if (it.kind == HomeApps.INPUTS) {
            openDrawer();
            for (int i = 0; i < drawerItems.size(); i++) {
                if (drawerItems.get(i).kind == HomeApps.INPUT) {
                    drawerIndex = i;
                    break;
                }
            }
            retarget(false);
            return;
        }
        boolean opened = HomeApps.open(activity, it, this, Math.round(r.left), Math.round(r.top),
                Math.round(r.width()), Math.round(r.height()));
        if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", it.label), NOTE_ERROR);
    }

    /** OK on a title: its page; one of your Jellyfin that TMDB doesn't know (or couldn't tell of) opens there. */
    private void openPick(Recs.Pick p, RectF from) {
        if (p == null) return;
        if (p.detailed && p.id > 0) {
            openInfo(p);
        } else if (p.jellyfin != null) {
            click.open();
            launchJellyfin(p.jellyfin, p.title, from == null ? new RectF(screen) : from);
        } else if (p.id > 0 && pickOpening != p) {   // its details aren't in yet (Favorites asks a long list): asked now, not at the refresh's turn
            pickOpening = p;
            click.open();
            recs.details(p, ready -> {
                if (pickOpening != p) return;
                pickOpening = null;
                Recs.Pick at = zone == Z_HERO ? currentPick() : zone == Z_CARDS && cardIndex < cards.size() ? cards.get(cardIndex) : null;
                if (!running || infoOpen || searchOpen || sheetOpen || at != p) return;   // moved on meanwhile
                if (ready == null) showToast(Ui.tr("Couldn't load this title."), NOTE_ERROR);
                else openInfo(ready);
            });
        }
    }
    private Recs.Pick pickOpening;   // OK on a card without its details: they are loading

    // MARK: - Holding OK: All Apps puts the app on the shelf or takes it off; on the shelf, the app is lifted to move

    private void hold() {
        if (searchOpen) {
            if (canRateResult()) rateCard(results.get(sIndex), resultRect(sIndex, resultCell), false);
        } else if (sheetOpen) toggleShelf();
        else if (canRateCard()) rateCard(cards.get(cardIndex), cardRects[slotOf(cardIndex)], true);
        else if (canRemoveWatch()) openWatchMenu();
        else startReorder();
    }

    private static final String OTHER_PICKS = "other picks", TRAILER = "trailer", REMIND = "remind";   // the menu's entries that are not verdicts (REMIND: 👍 for an upcoming title)
    private static final String FAVORITE = "favorite";   // the Info page's heart: a TMDB favorite, on New & upcoming's Favorites side
    private Recs.Pick heartAfterRating;   // the heart was pressed on a title not rated yet: the rating pills are open, and the rating hearts it
    private static final String DOWNLOAD = "download";   // the Info page's Download pill (Radarr), the last of the pills
    private static final String JELLYFIN = "jellyfin", JELLYFIN_PKG = Watching.JELLYFIN_PKG;   // the tile for a movie Radarr has on disk
    private static final String STREAM = "stream", STREMIO = "com.stremio.one";   // Stremio (with its Torrentio add-on) finds a stream for any title
    private static final String YOUTUBE_TV = "com.google.android.youtube.tv";

    /** The trailer in the YouTube app (its own page for the video; the app's home if it won't take the address). */
    private void playTrailer(Recs.Pick p, RectF from) {
        HomeApps.Item yt = HomeApps.app(YOUTUBE_TV, "YouTube", "https://www.youtube.com/watch?v=" + p.trailer);
        boolean opened = HomeApps.open(activity, yt, this, Math.round(from.left), Math.round(from.top),
                Math.round(from.width()), Math.round(from.height()));
        if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", "YouTube"), NOTE_ERROR);
    }

    /**
     * Stremio is on the TV, the title is out (an upcoming one streams nowhere yet) and one of your add-ons lists a stream
     * for it (or that can't be told). Not known yet: the tile stands in while it's asked, and goes if the answer is no.
     */
    private boolean streamable(Recs.Pick p) {
        infoStreamPending = false;
        if (p.upcoming() || !stremioOnTv()) return false;
        Integer known = StremioStreams.known(p);
        if (known != null) return known != StremioStreams.NO;
        infoStreamPending = true;
        StremioStreams.check(p, answer -> handler.post(() -> {
            if (!infoOpen || infoPick != p || !infoStreamPending) return;
            infoStreamPending = false;
            int at = infoActions.indexOf(STREAM);
            if (answer == StremioStreams.NO && at >= 0) {
                infoActions.remove(at);
                infoItems.remove(at);
                if (infoIndex > at) infoIndex--;
                else if (infoIndex == at) infoIndex = at > 0 && infoRow(at - 1) == 1 ? at - 1 : firstOfRow(0);   // the tile before it, or the first pill
                layoutInfoPills();
                aim(infoFocus, relRow >= 0 || epIn || infoName >= 0 ? -1 : infoIndex, true);   // the focus may be down in the rows, or on a name
            }
            invalidateOverlays();
            wake();
        }));
        return true;
    }

    private boolean stremioOnTv() {
        return HomeApps.launchIntent(activity.getPackageManager(), STREMIO) != null;
    }

    /** Stremio on the title's page (its IMDb id; Torrentio lists the streams there), or its search when TMDB has no id. */
    private void openStream(Recs.Pick p, RectF from) {
        String uri = p.imdbId != null ? "stremio:///detail/" + (p.kind.equals("tv") ? "series" : "movie") + "/" + p.imdbId
                : "stremio:///search?search=" + android.net.Uri.encode(p.title);
        Watching.launched(getContext(), p, STREMIO, uri);
        HomeApps.Item st = HomeApps.app(STREMIO, "Stremio", uri);
        boolean opened = HomeApps.open(activity, st, this, Math.round(from.left), Math.round(from.top),
                Math.round(from.width()), Math.round(from.height()));
        if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", "Stremio"), NOTE_ERROR);
    }

    /** Hold OK on a pick: say what you think of it (Feedback), with the TV's own dialog. */
    private boolean canRateCard() {
        return !sheetOpen && zone == Z_CARDS && cardIndex < cards.size() && cards.get(cardIndex).detailed && cards.get(cardIndex).id > 0;   // TMDB has no such title below 0
    }

    /**
     * Hold OK on a pick: its menu, a row of round buttons under the card (as a long press on Apple TV): the trailer,
     * Watched (how was it), your watchlist, and on a home card (`home`) Remove (it leaves the picks for good) and Other picks.
     * A search result gets no Remove: it isn't in a row to be removed from.
     */
    private void rateCard(Recs.Pick p, RectF base, boolean home) {
        okHeld = true;   // the release opens nothing
        menuVerdict = Account.verdict(getContext(), Recs.key(p));
        menuActions.clear();
        if (p.trailer != null && Kids.mayOpen(YOUTUBE_TV)) menuActions.add(TRAILER);   // the page (OK) has the rest: where it streams, Stremio
        if (p.upcoming()) {   // not out yet: nothing to judge, only to remember (your TMDB watchlist, shown first once it's on your apps)
            menuActions.add(REMIND);
            if (Feedback.UP.equals(menuVerdict)) menuVerdict = REMIND;
        } else {
            menuActions.add(Feedback.WATCHED);
            menuActions.add(Feedback.UP);
            if (home && p.jellyfin == null) menuActions.add(Feedback.DOWN);   // your own title isn't a pick to be taken out
        }
        if (home) menuActions.add(OTHER_PICKS);
        openMenu(p, base);
    }

    /** "Watched": how was it, as text pills under the card; the rating goes to the profile and to your TMDB account. */
    private void openRatingMenu(Recs.Pick p, RectF base) {
        menuActions.clear();
        for (String a : RATING_ACTIONS) menuActions.add(a);
        if (p.kind.equals("movie") && Account.watched(getContext(), Recs.key(p))) menuActions.add(UNWATCH);
        openMenu(p, base);
        menuPills = RATINGS;
        layoutMenu();
        int given = Account.watchedRating(getContext(), Recs.key(p));
        menuIndex = given > 0 ? Math.max(0, menuActions.indexOf("rate:" + given)) : 2;   // "Good" to start from
        aim(menuFocus, menuIndex, true);
        announceForAccessibility(Ui.tr("Watched") + ". " + menuLabel(menuActions.get(menuIndex)));
    }

    /** The chosen pill of the open menu: the filter's choices, or the title's rating. */
    private String chosen() {
        if (menuPills == POWER_MENU) return TvCare.SLEEP;   // where the focus starts (and what TalkBack reads first)
        if (menuPills == RATINGS) return menuPick == null ? "" : "rate:" + Account.watchedRating(getContext(), Recs.key(menuPick));
        if (menuPills == SEARCH_LANG) return recs.searchLang;
        if (menuPills == SEARCH_GENRE) return "genre:" + recs.searchGenres.replace(",", ",genre:");
        if (menuPills == DL_LIST) return dlChosen();
        return menuPills == FILTER ? filterChosen() : "";
    }

    /** A drop-down: a list in a panel under the filter, or the Search page's pill, that opened it. */
    private boolean panelMenu() {
        return menuPills == FILTER || menuPills == SEARCH_LANG || menuPills == SEARCH_GENRE || menuPills == DL_LIST;
    }

    private void rate(Recs.Pick p, int value) {
        Account.rate(getContext(), Recs.key(p), p.title, value);
        Feedback.add(getContext(), recs.item(p), Feedback.WATCHED, value);
        p.verdict = Feedback.WATCHED;
        recs.favoritesChanged();
        recs.rerank();
        recs.syncSoon();
        heroDirty = searchDirty = true;
        updateCards();   // watched: out of the rows
        showToast(Ui.trf("Watched · {n}/10", "n", value) + accountNote(), NOTE_DONE);
        if (infoOpen) layoutInfoPills();
    }

    /** The heart: a TMDB favorite, listed on New & upcoming's Favorites side; taken back, the title stays rated. */
    private void favorite(Recs.Pick p, boolean on) {
        Account.favorite(getContext(), Recs.key(p), p.title, on);
        recs.favoritesChanged();
        recs.syncSoon();
        updateCards();
        showToast((on ? Ui.tr("Added to Favorites") : Ui.tr("Taken out of Favorites")) + accountNote(), on ? NOTE_DONE : NOTE_INFO);
        if (infoOpen) layoutInfoPills();
        invalidateOverlays();
    }

    /** A film marked watched by mistake, or on Simkl: it can be picked again. */
    private void unwatch(Recs.Pick p) {
        String key = Recs.key(p);
        boolean rated = Account.watchedRating(getContext(), key) > 0;
        Account.unwatch(getContext(), key, p.title);
        Feedback.remove(getContext(), key);
        p.verdict = Account.verdict(getContext(), key);
        recs.rerank();
        if (rated) recs.syncSoon();
        heroDirty = searchDirty = true;
        updateCards();
        showToast(Ui.tr("Not watched") + (rated ? accountNote() : ""), NOTE_INFO);
        if (infoOpen) layoutInfoPills();
    }

    private void openMenu(Recs.Pick p, RectF base) {
        menuPick = p;
        heartAfterRating = null;
        if (p != null) {   // a title's menu: round buttons
            menuPills = NO_PILLS;
        }
        menuIndex = 0;
        // The card as it is drawn focused (grown 5 %, risen 6 px): it stays bright, the row sits under it.
        float grow = 1.05f, cx = base.centerX(), cy = base.centerY() - 6 * k;
        menuCard.set(cx - base.width() * grow / 2, cy - base.height() * grow / 2, cx + base.width() * grow / 2, cy + base.height() * grow / 2);
        layoutMenu();
        menuOpen = true;
        menuOkDown = false;
        menu.target = 1;
        for (Spring sp : menuFocus) sp.snap(0);
        aim(menuFocus, 0, false);
        heroDirty = true;
        click.open();
        if (p != null) announceForAccessibility(p.title + ". " + menuLabel(menuActions.get(0)));
        else announceForAccessibility(menuLabel(menuActions.get(Math.max(0, menuActions.indexOf(chosen())))));
        wake();
        invalidateOverlays();
    }

    private static final float MENU_TILE_H = 86;   // the Info page's "Watch on" tiles: 16:9

    /** The buttons centered under the card, kept inside the content width. */
    private void layoutMenu() {
        float w1 = L_BUTTON * k, h1 = L_BUTTON * k, gap = L_BUTTON_GAP * k;
        int n = menuActions.size();
        if (menuPills == NO_PILLS) w1 = h1 = 60 * k;   // the card's round buttons: smaller, so the row stays above the shelf
        if (menuPills == POWER_MENU) {   // centered on the screen, a little above the middle (the labels go under)
            float d = P_BUTTON * k, x = (w - n * d - (n - 1) * P_GAP * k) / 2, top = h * 0.42f - d / 2;
            for (int i = 0; i < n; i++, x += d + P_GAP * k) menuRects[i].set(x, top, x + d, top + d);
            return;
        }
        float width = 0;
        boolean pills = menuPills != NO_PILLS;
        String chosen = pills ? chosen() : "";
        if (pills) for (int i = 0; i < n; i++) menuLabels[i] = pillLabel(menuActions.get(i), chosen);
        if (panelMenu()) {   // a list, one entry a row, the chosen ones checked
            String checked = "," + chosen + ",";
            for (int i = 0; i < n; i++) {
                menuLabels[i] = menuLabel(menuActions.get(i));
                menuChecked[i] = checked.contains("," + menuActions.get(i) + ",");
                width = Math.max(width, lTip.measureText(menuLabels[i]));
            }
            float pad = DD_PAD * k;
            width = Math.max(300 * k, width + (DD_TEXT + 28) * k + 2 * pad);
            float left = Math.max(MARGIN * k, Math.min(CONTENT_R * k - width, menuCard.left)), top = menuCard.bottom + 8 * k;
            if (menuPills == FILTER) {   // beside its row of the filter panel, kept on the screen
                left = fPanel.left - width - 12 * k;
                top = Math.max(24 * k, Math.min(menuCard.top, h - 24 * k - n * DD_ROW * k - 2 * pad));
            }
            menuPanel.set(left, top, left + width, top + n * DD_ROW * k + 2 * pad);
            for (int i = 0; i < n; i++) menuRects[i].set(left + pad, top + pad + i * DD_ROW * k, left + width - pad, top + pad + (i + 1) * DD_ROW * k);
            return;
        }
        for (int i = 0; i < n; i++) width += (pills ? lTip.measureText(menuLabels[i]) + 2 * 28 * k : w1) + (i > 0 ? pillGap(i, gap) : 0);
        // A card's row sits under the card: the focused entry's name, then the row.
        float left = Math.max(MARGIN * k, Math.min(CONTENT_R * k - width, menuCard.centerX() - width / 2));
        float cy = menuCard.bottom + (pills ? 56 : 38) * k;   // close under the card: the buttons' name stays clear of the shelf
        if (menuPills == WATCH_MENU || (menuPills == RATINGS && infoOpen)) cy = menuCard.top - 56 * k;   // the card is at the foot of the screen: its pill sits above it; on the Info page the "Watch on" tiles are under the pill
        float x = left;
        for (int i = 0; i < n; i++) {
            float wi = pills ? lTip.measureText(menuLabels[i]) + 2 * 28 * k : w1;
            menuRects[i].set(x, cy - h1 / 2, x + wi, cy + h1 / 2);
            x += wi + (i + 1 < n ? pillGap(i + 1, gap) : gap);
        }
    }

    private static final float DD_ROW = 62, DD_PAD = 12, DD_TEXT = 58;   // a drop-down's rows; its text starts after the check mark

    /** The row of a menu's entry: a drop-down has one per row, every other menu is one row. */
    private int menuRow(int i) {
        return panelMenu() ? i : 0;
    }

    /** The next entry along the row of `at`, wrapping: past the row's last entry comes its first. */
    private int alongRow(int at, int dx) {
        int row = menuRow(at), n = menuActions.size();
        for (int step = 1; step < n; step++) {
            int i = wrap(at, dx * step, n);
            if (menuRow(i) == row) return i;
        }
        return at;
    }

    private void moveMenuFocus(int next) {
        menuIndex = next;
        aim(menuFocus, menuIndex, false);
        click.move();
        announceForAccessibility(menuLabel(menuActions.get(menuIndex)));
    }

    /** A pill's text: the chosen one carries a check mark (tvOS's pickers), so the focused pill stays white with dark text. */
    private String pillLabel(String action, String chosen) {
        boolean on = ("," + chosen + ",").contains("," + action + ",");   // chosen: one entry, or several comma separated
        return on ? "\u2713 " + menuLabel(action) : menuLabel(action);
    }

    /** A wider gap between two groups of pills in one row. */
    private float pillGap(int i, float gap) {
        return i > 0 && !pillGroup(menuActions.get(i)).equals(pillGroup(menuActions.get(i - 1))) ? 3 * gap : gap;
    }

    private static String pillGroup(String action) {
        int colon = action.indexOf(':');
        return colon < 0 ? "" : action.substring(0, colon);
    }

    private void closeMenu() {
        menuOpen = false;
        menu.target = 0;
        aim(menuFocus, -1, false);
        heroDirty = true;
        wake();
    }

    /** Keys while the menu is open: ← → along the row (↑ ↓ in a drop-down), OK chooses, Back (or up, down off a row) closes. */
    private boolean menuKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && !panelMenu()) {   // along the row
                    int next = alongRow(menuIndex, e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    if (next != menuIndex) moveMenuFocus(next);
                } else if (down && menuPills == FILTER && e.getRepeatCount() == 0 && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    closeMenu();   // the list sits left of its row in the filter panel: Right goes back to it
                    click.move();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0 && !okDown) menuOkDown = true;
                } else {
                    if (okDown) okDown = okHeld = false;   // the release of the hold that opened the menu
                    else if (menuOkDown && !e.isCanceled()) menuAct();
                    menuOkDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && e.getRepeatCount() == 0) {
                    boolean downward = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN;
                    if (panelMenu()) {   // the drop-down's next row, wrapping: above the first comes the last (Back leaves)
                        moveMenuFocus(wrap(menuIndex, downward ? 1 : -1, menuActions.size()));
                    } else {
                        closeMenu();
                        click.move();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) {
                    closeMenu();
                    click.move();
                }
                return true;
            default:
                return false;
        }
    }

    private void menuAct() {
        String a = menuActions.get(menuIndex);
        Recs.Pick p = menuPick;
        if (menuPills == FILTER) {
            chooseFilter(a);
            return;
        }
        if (menuPills == DL_LIST) {
            dlChoose(a);
            return;
        }
        if (menuPills == SEARCH_GENRE) {   // each on or off, and it stays open for the next
            click.open();
            String one = a.substring("genre:".length());
            recs.searchGenres = one.isEmpty() ? "" : Rows.toggled(recs.searchGenres, one, Genres.offered(recs.searchKind));
            searchFiltered();
            layoutMenu();
            aim(menuFocus, menuIndex, false);
            invalidateOverlays();
            announceForAccessibility(pillLabel(a, chosen()));
            return;
        }
        if (menuPills == SEARCH_LANG) {
            closeMenu();
            click.open();
            recs.searchLang = a;
            layoutMenu();
            searchFiltered();
            return;
        }
        closeMenu();
        click.open();
        if (menuPills == POWER_MENU) {
            menuPills = NO_PILLS;
            showToast(a.equals(TvCare.SLEEP) ? Ui.tr("Going to sleep…") : a.equals(TvCare.RESTART) ? Ui.tr("Restarting…") : Ui.tr("Shutting down…"), NOTE_POWER);
            TvCare.power(getContext(), a, (text, kind) -> { if (running) showToast(text, kind); });
            return;
        }
        if (menuPills == WATCH_MENU) {
            if (a.equals(REMOVE_WATCH) && menuEntry != null) removeWatch(menuEntry);
            menuEntry = null;
            menuPills = NO_PILLS;
            return;
        }
        if (menuPills == RATINGS) {
            boolean heart = heartAfterRating == p;
            heartAfterRating = null;
            if (a.equals(UNWATCH)) unwatch(p);
            else rate(p, Integer.parseInt(a.substring("rate:".length())));
            if (heart && !a.equals(UNWATCH)) favorite(p, true);
            layoutMenu();
            return;
        }
        if (a.equals(TRAILER)) {
            playTrailer(p, menuCard);
        } else if (a.equals(STREAM)) {
            openStream(p, menuCard);
        } else if (a.equals(OTHER_PICKS)) {
            otherPicks();
        } else if (a.equals(Feedback.WATCHED)) {
            openRatingMenu(p, menuCard);
        } else if (a.equals(REMIND)) {
            verdict(p, Feedback.UP);
        } else {
            verdict(p, a);
        }
    }

    /**
     * Your watchlist (UP) or Remove (DOWN) on a title, or the same one again to take it back; the row follows. On TMDB,
     * the watchlist is the watchlist and Remove a rating of ½ (Outbox: "not for me, didn't watch"); the nudge on the
     * profile stays here (Feedback).
     */
    private void verdict(Recs.Pick p, String a) {
        String key = Recs.key(p), given = Account.verdict(getContext(), key);
        boolean want = a.equals(Feedback.UP);
        if (a.equals(given)) {
            if (want) Account.want(getContext(), key, p.title, false);
            else Account.unrate(getContext(), key, p.title);
            if (want) remind(key, null, 0);
            Feedback.remove(getContext(), key);
            p.verdict = null;
            showToast((want ? Ui.tr("Taken off your watchlist") : Ui.tr("Back in your picks")) + accountNote(), NOTE_INFO);
        } else {
            if (want) Account.want(getContext(), key, p.title, true);
            else Account.rate(getContext(), key, p.title, Outbox.DOWN_RATING);
            long now = System.currentTimeMillis();
            if (want && p.upcoming()) remind(key, p.title, p.streamingAt > now ? p.streamingAt : p.inCinemas > now ? p.inCinemas : p.releasedAt);
            Feedback.add(getContext(), recs.item(p), a);
            p.verdict = a;
            showToast((want ? Ui.tr("Added to your watchlist") : Ui.tr("Removed: it won't be picked again")) + accountNote(), want ? NOTE_DONE : NOTE_INFO);
        }
        recs.rerank();
        recs.syncSoon();
        heroDirty = searchDirty = true;
        updateCards();   // Remove (and Watched) leave the row, the watchlist comes first, a verdict taken back shows again
    }

    /**
     * "Remind me" on a title that isn't out: kept as key, day and name (in home-ui, which the backup copies) until its
     * day, when a notice says so on the home screen (checkNotices). A null title takes the reminder back.
     */
    private void remind(String key, String title, long at) {
        StringBuilder out = new StringBuilder();
        for (String line : ui.getString("reminders", "").split("\n")) {
            if (!line.isEmpty() && !line.startsWith(key + "\t")) out.append(line).append('\n');
        }
        if (title != null && at > System.currentTimeMillis()) out.append(key).append('\t').append(at).append('\t').append(title.replace('\n', ' ').replace('\t', ' ')).append('\n');
        ui.edit().putString("reminders", out.toString()).apply();
    }

    /** The reminded titles whose day has come, as {key, name}: each is told once. */
    private List<String[]> dueReminders() {
        List<String[]> due = new ArrayList<>();
        StringBuilder keep = new StringBuilder();
        for (String line : ui.getString("reminders", "").split("\n")) {
            String[] part = line.split("\t", 3);
            if (part.length < 3) continue;
            long at;
            try { at = Long.parseLong(part[1]); } catch (NumberFormatException e) { continue; }
            if (at <= System.currentTimeMillis()) due.add(new String[] {part[0], part[2]});
            else keep.append(line).append('\n');
        }
        if (!due.isEmpty()) ui.edit().putString("reminders", keep.toString()).apply();
        return due;
    }

    /** New episodes into the bell, each once. Said one by one up to two series, together beyond. */
    private void noteEpisodes(List<NewEpisodes.Notice> aired) {
        int told = 0;
        List<String> say = new ArrayList<>();
        for (NewEpisodes.Notice e : aired) {
            if (!series.take(e)) continue;
            told++;
            inbox = Inbox.addEpisodes(inbox, "tv:" + e.show, e.title, e.episode, e.count, System.currentTimeMillis());
            say.add(e.count > 1 ? Ui.trf("{count}: {title}", "count", newEpisodes(e.count), "title", e.title)
                    : Ui.trf("New episode: {title} S{s} · E{e}", "title", e.title, "s", e.episode / 10000, "e", e.episode % 10000));
        }
        if (told == 0) return;
        saveInbox();
        if (told > 2) showToast(Ui.plural("plural|one:New episodes of {n} series|other:New episodes of {n} series", told), NOTE_INFO);
        else for (String t : say) showToast(t, NOTE_INFO);
    }

    private static String newEpisodes(int n) {
        return Ui.plural("plural|one:{n} new episode|other:{n} new episodes", n);
    }

    /** What the toast adds about TMDB: nothing when the token works, else why it waits. */
    private String accountNote() {
        if (recs.tokenRefused()) return " · " + Ui.tr("TMDB refused its token: connect the account again in Connected Services");
        if (!recs.hasAccount()) return " · " + Ui.tr("TMDB will get it once its token is on the TV");
        return "";
    }

    /** The entry's symbol; `given` for a verdict already given (the watchlist: a plus to add, the bookmark once on it). */
    private static String menuSymbol(String action, boolean given) {
        switch (action) {
            case Feedback.WATCHED: return "check";
            case FAVORITE: return given ? "heart" : "heart_outline";
            case TRAILER: return "trailer";
            case STREAM: case EPISODE: return "play";
            case EPISODES: return "layers";
            case Feedback.UP: return given ? "bookmark" : "add";
            case Feedback.DOWN: return "hide";
            case Feedback.HIDE: return "hide";
            case REMIND: return "bell";
            case DOWNLOAD: return "download";
            case TvCare.SLEEP: return "bedtime";
            case TvCare.RESTART: return "sync";
            case TvCare.SHUT_DOWN: return "power";
            default: return "shuffle";
        }
    }

    /** What a verdict already given says, with what OK does now. */
    private static String givenLabel(String action) {
        switch (action) {
            case Feedback.UP: return Ui.tr("On your watchlist · OK takes it off");
            case Feedback.DOWN: return Ui.tr("Removed · OK puts it back");
            case REMIND: return Ui.tr("Reminder set · OK cancels it");
            default: return Ui.trf("{label} · given", "label", menuLabel(action));
        }
    }

    private static String menuLabel(String action) {
        if (action.startsWith("genre:")) return genreLabel(action.substring("genre:".length()));
        if (action.startsWith("copy:")) return action.length() > "copy:".length() ? action.substring("copy:".length()) : Ui.tr("All qualities");
        if (action.endsWith(":" + Languages.INTL)) return Ui.tr("International");   // the region, and the tab's name after it ("lang:")
        if (action.endsWith(":" + Languages.INDIA)) return Ui.tr("Indian");
        if (action.endsWith(":" + Languages.SOUTH)) return Ui.tr("South Indian");
        if (action.startsWith("lang:") && action.length() > "lang:".length()) return Ui.contentLanguage(action.substring("lang:".length()));
        if (action.startsWith("dll:") || action.startsWith("dls:")) {   // the download picker's lists: Radarr's names as they are
            return action.length() > 4 ? action.substring(4) : action.startsWith("dll:") ? Ui.tr("All languages") : Ui.tr("All sites");
        }
        if (Languages.known(action)) return Ui.contentLanguage(action);   // Search's
        switch (action) {
            case "": return Ui.tr("All languages");
            case "all": case "r-all": return Ui.tr("All time");
            case "r-month": return Ui.tr("Month");
            case "r-year": return Ui.tr("Year");
            case "mode:trend": return Ui.tr("Trending");
            case "mode:rated": return Ui.tr("Top rated");
            case Feedback.WATCHED: return Ui.tr("Mark as watched");
            case UNWATCH: return Ui.tr("Not watched");
            case "rate:4": return Ui.tr("Not for me");
            case "rate:6": return Ui.tr("Okay");
            case "rate:8": return Ui.tr("Good");
            case "rate:10": return Ui.tr("Loved it");
            case "when:": return Ui.tr("All");
            case "side:": return JellyfinUser.on() ? Ui.tr("All") : Ui.tr("Watchlist");
            case "when:out": return Ui.tr("New releases");
            case "when:soon": return Ui.tr("Upcoming");
            case "when:tmv": return "TamilRockz";
            case "when:yts": return "YTS";
            case "side:" + Recs.FAV: return Ui.tr("Favorites");
            case "show:": return Ui.tr("Favorites & top rated");
            case "show:" + Recs.SHOW_HEARTS: return Ui.tr("Favorites only");
            case "show:" + Recs.SHOW_TOP: return Ui.tr("Top rated only");
            case "show:" + Recs.SHOW_ALL: return Ui.tr("Everything watched");
            case "dlo:0": return Ui.tr("Best match");
            case "dlo:1": return Ui.tr("Most seeders");
            case "dlo:2": return Ui.tr("Smallest");
            case "dlo:3": return Ui.tr("Newest");
            case "sort:": return Ui.tr("Recently added");
            case "sort:" + Recs.SORT_MINE: return Ui.tr("My rating");
            case "sort:" + Recs.SORT_NEW: return Ui.tr("Newest release");
            case "sort:" + Recs.SORT_RATED: return Ui.tr("IMDb rating");
            case "sort:" + Recs.YTS_LATEST: return Ui.tr("Latest movies");
            case "sort:" + Recs.YTS_TREND: return Ui.tr("Trending");
            case "sort:" + Recs.YTS_POP: return Ui.tr("sort|Popular");
            case "side:" + Recs.WATCH: return Ui.tr("Watchlist");
            case "side:" + Recs.LIBRARY: return Ui.tr("My library");
            case "kind:": return Ui.tr("Movies · Series");
            case CLEAR_FILTERS: return Ui.tr("filter|Clear");
            case "kind:movie": return Ui.tr("Movies");
            case "kind:tv": return Ui.tr("Series");
            case "day": return Ui.tr("Today");
            case "week": return Ui.tr("Week");
            case "month": return Ui.tr("Month");
            case REMOVE_WATCH: return Ui.tr("Remove from Continue Watching");
            case TRAILER: return Ui.tr("Trailer");
            case STREAM: return "Stremio";   // a name, not translated
            case DOWNLOAD: return Ui.tr("Download");
            case REMIND: return Ui.tr("Remind me");
            case "lang:": return Ui.tr("All languages");
            case "region:": return Ui.tr("All regions");
            case Feedback.UP: return Ui.tr("Add to watchlist");
            case Feedback.DOWN: return Ui.tr("Remove");
            case Feedback.HIDE: return Ui.tr("Hide this title");
            case TvCare.SLEEP: return Ui.tr("Sleep");
            case TvCare.RESTART: return Ui.tr("Restart");
            case TvCare.SHUT_DOWN: return Ui.tr("Shut down");
            default: return Ui.tr("Other picks");
        }
    }

    private static String genreLabel(String genre) {
        switch (genre) {
            case "action": return Ui.tr("genre|Action");
            case "comedy": return Ui.tr("genre|Comedy");
            case "thriller": return Ui.tr("genre|Thriller");
            case "crime": return Ui.tr("genre|Crime");
            case "horror": return Ui.tr("genre|Horror");
            case "romance": return Ui.tr("genre|Romance");
            case "family": return Ui.tr("genre|Family");
            case "drama": return Ui.tr("genre|Drama");
            case "history": return Ui.tr("genre|History");
            case "war": return Ui.tr("genre|War");
            default: return Ui.tr("All genres");
        }
    }

    private static final int GIVEN = 0xFF30D158;   // the verdict you gave: Apple's green

    /** The card's menu: the screen dims around the card; under it, round glass buttons (the focused one white). */
    private void drawMenu(Canvas c) {
        float m = Ui.clamp(menu.value);
        if (m <= 0.001f || (menuPick == null && menuPills == NO_PILLS)) return;
        applyTone();
        c.save();
        // The hole in the dim frames the card (rounded corners); a drop-down has none.
        boolean power = menuPills == POWER_MENU;
        if (!panelMenu() && !power) {
            float hole = 18 * k * 1.05f;
            menuClip.rewind();
            menuClip.addRoundRect(menuCard, hole, hole, Path.Direction.CW);
            c.clipOutPath(menuClip);
        }
        if (menuPills != FILTER && menuPills != DL_LIST) c.drawColor(Ui.alpha(0xFF000000, (power ? 0.6f : 0.5f) * m));   // under a filter's list the cards change as you choose
        c.restore();
        int save = c.saveLayerAlpha(0, 0, w, h, Math.round(255 * m));
        float rise = (1 - m) * 20 * k;
        if (power) {   // no box: the background's own blurred photo over everything, darkened, the buttons float on it
            if (bgTo != null) drawLightImage(c, bgTo, 1);
            c.drawColor(Ui.alpha(0xFF000000, 0.45f));
            int was = lTip.getColor();
            lTip.setColor(0xFFFFFFFF);
            lTip.setAlpha(200);
            c.drawText(Ui.tr("Turn off the TV"), w / 2f, menuRects[0].top + rise - 90 * k, lTip);
            lTip.setColor(was);
        }
        if (menuPills != NO_PILLS && !power) {   // text pills: the chosen one with a check mark, the focused one white
            if (panelMenu()) {
                drawDropDown(c, rise);
                c.restoreToCount(save);
                return;
            }
            for (int i = 0; i < menuActions.size(); i++) {
                RectF r = menuRects[i];
                float f = Ui.clamp(menuFocus[i].value), s = 1 + 0.06f * f, rad = r.height() / 2 * s;
                cell.set(r.centerX() - r.width() * s / 2, r.centerY() + rise - r.height() * s / 2, r.centerX() + r.width() * s / 2, r.centerY() + rise + r.height() * s / 2);
                tmp.set(cell);
                tmp.offset(0, (6 + 8 * f) * k);
                shadow.setColor(Ui.alpha(0xFF000000, 0.3f + 0.2f * f));
                shadows.draw(c, tmp, rad, SHADOW_BLUR * k, shadow);
                fill.setShader(null);   // the same dark base as the circles: every pill the same shade whatever is behind it
                fill.setColor(Ui.alpha(SMOKE, 0.7f * (1 - f)));
                c.drawRoundRect(cell, rad, rad, fill);
                scene.liquid(c, cell, rad, SMOKE, 0.5f, 0.01f, 12 * k, 8 * k, 0.45f, 1 - f);
                if (f > 0.01f) {
                    fill.setShader(null);
                    fill.setColor(Ui.alpha(0xFFFFFFFF, f));
                    c.drawRoundRect(cell, rad, rad, fill);
                }
                lTip.setColor(blend(0xEBFFFFFF, L_INK, f));
                lTip.setAlpha(255);
                c.drawText(menuLabels[i], cell.centerX(), cell.centerY() + Ui.halfCap(lTip), lTip);
            }
            lTip.setColor(tone(L_INK, WHITE));
            c.restoreToCount(save);
            return;
        }
        for (int i = 0; i < menuActions.size(); i++) {
            String a = menuActions.get(i);
            RectF r = menuRects[i];
            float f = Ui.clamp(menuFocus[i].value), s = 1 + 0.1f * f, rad = r.width() / 2 * s;
            float cx = r.centerX(), cy = r.centerY() + rise;
            boolean given = a.equals(menuVerdict);
            cell.set(cx - rad, cy - rad, cx + rad, cy + rad);
            tmp.set(cell);
            tmp.offset(0, (6 + 8 * f) * k);
            shadow.setColor(Ui.alpha(0xFF000000, 0.3f + 0.2f * f));
            shadows.draw(c, tmp, rad, SHADOW_BLUR * k, shadow);
            if (power && f > 0.01f) {   // the focused button glows softly
                tmp.set(r);   // fixed size, not the growing cell: Shadows caches one mask per radius
                tmp.offset(0, rise);
                tmp.inset(-14 * k, -14 * k);
                shadow.setColor(Ui.alpha(0xFFFFFFFF, 0.28f * f));
                shadows.draw(c, tmp, tmp.width() / 2, DEEP_BLUR * k, shadow);
            }
            // A dark disc under the glass: the glass bends what's behind it, and a circle over the shelf's bright rim (or a
            // light part of the picture) came out lighter than its neighbours, as if focused.
            fill.setShader(null);
            fill.setColor(Ui.alpha(SMOKE, 0.7f * (1 - f)));
            c.drawCircle(cx, cy, rad, fill);
            scene.liquid(c, cell, rad, SMOKE, 0.5f, 0.01f, 12 * k, 8 * k, 0.45f, 1 - f);
            if (f > 0.01f) {
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, f));
                c.drawCircle(cx, cy, rad, fill);
            }
            float pt = 27 * k * s * r.width() / (L_BUTTON * k);
            if (!drawBrand(c, a, cx, cy, pt)) Symbols.draw(getContext(), c, menuSymbol(a, given), cx, cy, pt, given ? GIVEN : blend(0xEBFFFFFF, L_INK, f));
            if (power) powerTip(c, a, cx, r.bottom + rise, f);
            else if (f > 0.01f) menuTip(c, given ? givenLabel(a) : menuLabel(a), f, rise);
        }
        c.restoreToCount(save);
    }

    /** A drop-down: dark glass, a row per entry, the chosen ones with a check mark, the focused one white. */
    private void drawDropDown(Canvas c, float rise) {
        float rad = 30 * k;
        tmp.set(menuPanel);
        tmp.offset(0, rise + 12 * k);
        shadow.setColor(Ui.alpha(0xFF000000, 0.45f));
        shadows.draw(c, tmp, rad, DEEP_BLUR * k, shadow);
        tmp.set(menuPanel);
        tmp.offset(0, rise);
        fill.setShader(null);
        fill.setColor(Ui.alpha(INK, 0.94f));
        c.drawRoundRect(tmp, rad, rad, fill);
        scene.liquid(c, tmp, rad, INK, 0.5f, 0.01f, 12 * k, 8 * k, 0.35f, 1);
        lTip.setTextAlign(Paint.Align.LEFT);
        for (int i = 0; i < menuActions.size(); i++) {
            float f = Ui.clamp(menuFocus[i].value);
            cell.set(menuRects[i]);
            cell.offset(0, rise);
            if (f > 0.01f) {
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, f));
                c.drawRoundRect(cell, 20 * k, 20 * k, fill);
            }
            int ink = blend(0xEBFFFFFF, L_INK, f);
            lTip.setColor(ink);
            lTip.setAlpha(255);
            String copy = copySymbol(menuActions.get(i));
            if (copy != null) {   // the quality list: each copy's symbol in its colour, the check after the name
                Symbols.draw(getContext(), c, copy, cell.left + 32 * k, cell.centerY(), 24 * k, blend(copy.equals("videocam") ? COPY_CINEMA : COPY_GOOD, L_INK, f));
                if (menuChecked[i]) Symbols.draw(getContext(), c, "check", cell.right - 32 * k, cell.centerY(), 24 * k, ink);
            } else if (menuChecked[i]) {
                Symbols.draw(getContext(), c, "check", cell.left + 32 * k, cell.centerY(), 24 * k, ink);
            }
            c.drawText(menuLabels[i], cell.left + DD_TEXT * k, cell.centerY() + Ui.halfCap(lTip), lTip);
        }
        lTip.setTextAlign(Paint.Align.CENTER);
        lTip.setColor(tone(L_INK, WHITE));
    }

    /**
     * The trailer and Stremio in their own colors: YouTube's red play button, Stremio's purple diamond (drawn here, the
     * size of a symbol at `pt`). False for any other action.
     */
    private boolean drawBrand(Canvas c, String action, float cx, float cy, float pt) {
        boolean yt = TRAILER.equals(action);
        if (!yt && !STREAM.equals(action)) return false;
        float e = pt * 1.05f;   // about the symbols' ink
        fill.setShader(null);
        brandPath.rewind();
        if (yt) {
            float hw = e * 0.72f, hh = e * 0.5f;
            tmp.set(cx - hw, cy - hh, cx + hw, cy + hh);
            fill.setColor(0xFFFF0033);
            c.drawRoundRect(tmp, hh * 0.55f, hh * 0.55f, fill);
            float t = hh * 0.5f;
            brandPath.moveTo(cx - t * 0.75f, cy - t);
            brandPath.lineTo(cx + t * 1.05f, cy);
            brandPath.lineTo(cx - t * 0.75f, cy + t);
        } else {
            float d = e * 0.66f;
            brandPath.moveTo(cx, cy - d);
            brandPath.lineTo(cx + d, cy);
            brandPath.lineTo(cx, cy + d);
            brandPath.lineTo(cx - d, cy);
            brandPath.close();
            fill.setColor(0xFF7B5BF5);
            c.drawPath(brandPath, fill);
            brandPath.rewind();
            float t = d * 0.42f;
            brandPath.moveTo(cx - t * 0.7f, cy - t);
            brandPath.lineTo(cx + t, cy);
            brandPath.lineTo(cx - t * 0.7f, cy + t);
        }
        brandPath.close();
        fill.setColor(0xFFFFFFFF);
        c.drawPath(brandPath, fill);
        return true;
    }

    /** Turn off's labels: every name under its button, and what the focused one means under that. */
    private void powerTip(Canvas c, String a, float cx, float bottom, float f) {
        int was = lTip.getColor();
        lTip.setColor(0xFFFFFFFF);
        lTip.setAlpha(Math.round(255 * (0.6f + 0.4f * f)));
        c.drawText(menuLabel(a), cx, bottom + 56 * k, lTip);
        if (f > 0.01f) {
            lTip.setAlpha(Math.round(150 * f));
            c.drawText(a.equals(TvCare.SLEEP) ? Ui.tr("Wakes in seconds") : a.equals(TvCare.RESTART) ? Ui.tr("Starts fresh in about a minute")
                    : Ui.tr("Off until the power button"), cx, bottom + 96 * k, lTip);
        }
        lTip.setColor(was);
    }

    /** The focused entry's name, under the card's row of buttons, white on the dim. */
    private void menuTip(Canvas c, String label, float f, float rise) {
        int was = lTip.getColor();
        lTip.setColor(0xFFFFFFFF);
        lTip.setAlpha(Math.round(255 * f));
        c.drawText(label, menuCard.centerX(), menuRects[0].bottom + rise + 30 * k, lTip);
        lTip.setColor(was);
    }

    /** TalkBack's long click on an app in All Apps (once per press, if the remote's hold also arrives). */
    private void a11yHold() {
        if (SystemClock.uptimeMillis() - toggledAt < 1000) return;
        if (okDown) okHeld = true;     // the remote's release must not open the app
        if (!sheetOpen && canRemoveWatch()) {
            openWatchMenu();
            return;
        }
        toggleShelf();
    }

    private boolean canToggleShelf(int i) {
        if (Kids.on() || !sheetOpen || i >= others.size()) return false;
        HomeApps.Item it = others.get(i);
        return it.kind == HomeApps.APP && it.pkg != null;
    }

    /** Puts the focused app at the end of the shelf, or takes it off if it's there; a toast says which. */
    private void toggleShelf() {
        handler.removeCallbacks(holdStart);
        holdArmed = false;
        if (!canToggleShelf(gridIndex)) return;
        okHeld = true;
        toggledAt = SystemClock.uptimeMillis();
        final HomeApps.Item it = others.get(gridIndex);
        final Context c = getContext().getApplicationContext();
        click.open();
        LOADER.execute(() -> {
            // On the shelf means shown there: installed and within the limit, as in Settings > Shelf.
            List<String> list = new ArrayList<>(HomeApps.shelfPackages(c));
            PackageManager pm = c.getPackageManager();
            int max = HomeApps.maxShelf(c), shown = 0;
            boolean on = false;
            for (String p : list) {
                if (shown >= max) break;
                if (HomeApps.launchIntent(pm, p) == null) continue;
                shown++;
                on |= p.equals(it.pkg);
            }
            final String text;
            list.remove(it.pkg);
            if (on) {
                text = Ui.trf("Removed from the shelf: {app}", "app", it.label);
            } else {
                if (shown >= max) {
                    handler.post(() -> showToast(Ui.tr("The shelf is full. Make room in Free My TV › Shelf."), NOTE_ERROR));
                    return;
                }
                list.add(it.pkg);
                text = Ui.trf("Added to the shelf: {app}", "app", it.label);
            }
            Prefs.setShelf(list);   // here, so the next hold reads the new list
            handler.post(() -> {
                shelfEdited = true;
                showToast(text, NOTE_DONE);
                reload();
            });
        });
    }

    // MARK: - Moving apps on the shelf

    private boolean canReorder() {
        if (Kids.on() || sheetOpen || zone != Z_SHELF || shelfIndex >= shelf.size() || shelf.size() < 2) return false;
        HomeApps.Item it = shelf.get(shelfIndex);
        return it.kind == HomeApps.APP && it.pkg != null;
    }

    private void startReorder() {
        handler.removeCallbacks(holdStart);
        holdArmed = false;
        if (reordering || !canReorder()) return;
        wake();
        reordering = reorderAnim = okHeld = true;
        reorderOrigin = new ArrayList<>(shelf);
        liftIndex = shelfIndex;
        reorderAt = SystemClock.uptimeMillis();
        moveLift.target = 1;
        click.open();
        showToast(Ui.tr("← → to move · OK to drop · Back to cancel"), NOTE_INFO);
        retarget(false);    // TalkBack reads "Moving <app>, position i of n"
    }

    /** Keys while moving an app: nothing else on the home screen gets them (system keys still go to the system). */
    private boolean reorderKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) shiftReorder(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // The press that lifted the app is still held: its repeats and release do nothing; a new press drops it.
                if (down && e.getRepeatCount() == 0) {
                    okDown = okHeld = false;
                    dropReorder();
                } else if (!down) {
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) {
                        cancelReorder(false);
                        click.move();
                    }
                    backDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    /** Swaps the lifted app with its neighbor; both slide from where they are to their new slots. */
    private void shiftReorder(int dx) {
        int i = shelfIndex, j = i + dx;
        if (j < 0 || j >= shelf.size()) return;
        HomeApps.Item it = shelf.get(i);
        shelf.set(i, shelf.get(j));
        shelf.set(j, it);
        Spring f = tileFocus[i];
        tileFocus[i] = tileFocus[j];
        tileFocus[j] = f;
        Spring s = tileSlide[i];
        tileSlide[i] = tileSlide[j];
        tileSlide[j] = s;
        float d = tileRects[i].left - tileRects[j].left;
        tileSlide[j].value += d;
        tileSlide[i].value -= d;
        if (tileShaders.length == shelf.size()) {
            LinearGradient g = tileShaders[i];
            tileShaders[i] = tileShaders[j];
            tileShaders[j] = g;
        }
        shelfIndex = liftIndex = j;
        reorderAnim = true;
        wake();
        retarget(false);
        click.move();
    }

    /** OK: drops the app where it is and saves the shelf's new order. */
    private void dropReorder() {
        if (!reordering) return;
        reordering = false;
        moveLift.target = 0;
        boolean changed = false;
        for (int i = 0; i < shelf.size() && !changed; i++) changed = shelf.get(i) != reorderOrigin.get(i);
        reorderOrigin = null;
        click.open();
        retarget(false);
        if (!changed) return;
        final List<String> order = new ArrayList<>();
        for (HomeApps.Item it : shelf) order.add(it.pkg);
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            // The saved list may hold more than the shelf shows (apps not installed, past the limit): the shown ones
            // take their new order in the same slots, the others stay where they were.
            List<String> all = HomeApps.shelfPackages(c), out = new ArrayList<>(all);
            int next = 0;
            for (int s = 0; s < out.size() && next < order.size(); s++) {
                if (order.contains(out.get(s))) out.set(s, order.get(next++));
            }
            if (next < order.size()) {
                out = new ArrayList<>(order);
                for (String p : all) if (!order.contains(p)) out.add(p);
            }
            final List<String> save = out;
            handler.post(() -> Prefs.setShelf(save));
        });
    }

    /** Back, or leaving the home screen: the original order comes back (sliding, unless `snap`). */
    private void cancelReorder(boolean snap) {
        if (!reordering && !reorderAnim) return;
        if (reordering) {
            reordering = false;
            moveLift.target = 0;
            int n = shelf.size();
            if (reorderOrigin != null && reorderOrigin.size() == n) {
                HomeApps.Item lifted = shelf.get(shelfIndex);
                Spring[] focus = new Spring[n], slide = new Spring[n];
                LinearGradient[] shaders = tileShaders.length == n ? new LinearGradient[n] : tileShaders;
                for (int a = 0; a < n; a++) {
                    int b = shelf.indexOf(reorderOrigin.get(a));
                    focus[a] = tileFocus[b];
                    slide[a] = tileSlide[b];
                    slide[a].value += tileRects[b].left - tileRects[a].left;
                    if (shaders != tileShaders) shaders[a] = tileShaders[b];
                }
                shelf = reorderOrigin;
                tileFocus = focus;
                tileSlide = slide;
                tileShaders = shaders;
                shelfIndex = liftIndex = shelf.indexOf(lifted);
            }
            reorderOrigin = null;
            retarget(snap);
        }
        if (snap) {
            moveLift.snap(0);
            for (Spring s : tileSlide) s.snap(0);
            wiggle = 0;
            liftIndex = -1;
            reorderAnim = false;
            tilesDirty = true;
        } else {
            wake();
        }
    }

    /** One frame of the move: the slides, the lift and the wiggle. Returns true while any of them moves. */
    private boolean stepReorder(float dt, long up) {
        boolean moving = step(tileSlide, dt) | moveLift.step(dt);
        if (reordering || moveLift.value > 0.001f) {
            wiggle = WIGGLE_DEG * (float) Math.sin((up - reorderAt) * (2 * Math.PI / WIGGLE_MS));
            moving = true;
        } else {
            wiggle = 0;
        }
        reorderAnim = moving;
        return moving;
    }

    // MARK: - Info page (OK on a title): synopsis, who made it, ratings, trailer, Watch on and your verdict, over everything

    private void openInfo(Recs.Pick p) {
        infoBack.clear();
        openInfo(p, !searchOpen);
    }

    /** `inRow`: the title is one of the home rows' (Remove takes it out of them; a search result or a related title isn't). */
    private void openInfo(Recs.Pick p, boolean inRow) {
        infoPick = p;
        infoInRow = inRow;
        infoIndex = 0;   // the first entry: an app of the TV's when it has one, so OK again plays it there
        infoActions.clear();
        infoItems.clear();
        epOn = p.kind.equals("tv") && p.id > 0;   // a series: room for its episodes from the start, so the rows under them never jump
        epIn = epOnChip = epOpen = epNone = false;
        epPan.snap(0);
        epView.snap(0);
        eps = new ArrayList<>();
        epSeasons = new ArrayList<>();
        epFocus = new Spring[0];
        epSeason = epNext = -1;
        epIndex = epWant = 0;
        epPill = Ui.tr("Play");
        // Where to watch first (your own copy, the TV's apps, then Stremio), then the trailer, then your verdict.
        if (p.jellyfin != null && jellyfinOnTv()) {
            infoActions.add(JELLYFIN);
            infoItems.add(HomeApps.serviceByPackage(getContext(), JELLYFIN_PKG, "Jellyfin"));
        } else if (p.jellyfin != null) {
            showToast(Ui.tr("The Jellyfin app isn't on this TV"), NOTE_ERROR);
        }
        if (p.pkg != null) {
            infoActions.add(p.app);
            infoItems.add(HomeApps.service(getContext(), p.app, p.pkg));
            for (String[] alt : p.alts) {
                if (infoActions.size() >= INFO_MAX - (downloadOn(p) || epOn ? 8 : 6)) break;   // room for Stremio, Jellyfin, Download (or a series' two episode pills), the trailer and four verdicts (the heart too)
                infoActions.add(alt[0]);
                infoItems.add(HomeApps.service(getContext(), alt[0], alt[1]));
            }
        }
        if (streamable(p)) {
            infoActions.add(STREAM);
            infoItems.add(null);
        }
        if (epOn) {
            infoActions.add(EPISODE);
            infoItems.add(null);
            infoActions.add(EPISODES);
            infoItems.add(null);
        }
        if (p.trailer != null && Kids.mayOpen(YOUTUBE_TV)) {
            infoActions.add(TRAILER);
            infoItems.add(null);
        }
        int dlAt = infoActions.size();   // Download: the first round button (after the trailer); last once Jellyfin has it
        if (p.upcoming()) {
            infoActions.add(REMIND);
            infoItems.add(null);
        } else {
            infoActions.add(Feedback.WATCHED);
            infoItems.add(null);
            if (p.id > 0 && !Kids.on()) {   // one only Jellyfin knows has no TMDB page to heart
                infoActions.add(FAVORITE);
                infoItems.add(null);
            }
            infoActions.add(Feedback.UP);
            infoItems.add(null);
            if (inRow && p.jellyfin == null) {   // Remove: only a title in the picks (a search result isn't in a row)
                infoActions.add(Feedback.DOWN);
                infoItems.add(null);
            }
        }
        if (downloadOn(p)) {   // whatever Stremio's add-ons say: Radarr has indexers of its own (the picker says so when they find nothing)
            if (infoActions.contains(JELLYFIN)) dlAt = infoActions.size();
            infoActions.add(dlAt, DOWNLOAD);
            infoItems.add(dlAt, null);
        }
        // The arrays hold INFO_MAX entries: one button more than the count above knows of costs the last ones, not a crash.
        while (infoActions.size() > INFO_MAX) {
            infoActions.remove(infoActions.size() - 1);
            infoItems.remove(infoItems.size() - 1);
        }
        infoExpanded = infoOnMore = false;
        infoName = -1;
        aim(nameFocus, -1, true);
        infoMore.snap(0);
        infoQ = queueItem(p);
        if (downloadOn(p) || (JellyfinUser.on() && p.id > 0 && !p.upcoming())) checkLibrary(p);
        if (downloadOn(p)) {
            if (infoQ != null) pollQueue();   // its progress, fresh
        }
        loadInfoPhoto(p);
        infoRel = recs.related(p);
        recs.ratings(p);
        layoutInfo();
        relRow = -1;   // its own rows: at the top of the page, the hint once they are in
        relOpening = null;
        relShimmer = false;
        relIndex[0] = relIndex[1] = 0;
        infoScroll.snap(0);
        relIn.snap(infoRel != null ? 1 : 0);
        layoutRel();
        aimRel(true);
        layoutEpisodes();
        loadEpisodes();
        aimEp(true);
        infoOpen = true;
        info.target = 1;
        for (Spring sp : infoFocus) sp.snap(0);
        aim(infoFocus, infoIndex, false);   // the ring on the focused entry (aimed at slot 0, the first Right looked like a skip)
        recs.backdrop(p);   // its photo, if not ready yet
        click.open();
        announceForAccessibility(p.title + ". " + infoMeta + ". " + p.overview);
        wake();
        invalidateOverlays();
        spoken.focusMoved();
    }

    /** Radarr is set up (address and key in config.properties) and the title is a movie TMDB knows that is out to stream or buy. */
    private static boolean downloadOn(Recs.Pick p) {
        return radarrOn() && p.kind.equals("movie") && p.id > 0 && !unreleased(p);
    }

    /** Not out digitally yet: upcoming, a release date ahead (a search result), or only in cinemas so far (dates 0 = unknown). */
    private static boolean unreleased(Recs.Pick p) {
        long now = System.currentTimeMillis();
        return p.upcoming() || p.releasedAt > now || p.streamingAt > now;
    }

    /** The movie's download in Radarr's queue, or null. */
    private Downloads.Item queueItem(Recs.Pick p) {
        if (p == null || !downloadOn(p)) return null;
        for (Downloads.Item it : queue) if (it.tmdbId == p.id) return it;
        return null;
    }

    /** The title is in Jellyfin (asked when connected, else Radarr has its file) and its app is on the TV: a Jellyfin tile leads "Watch on". */
    private void checkLibrary(final Recs.Pick p) {
        if (infoActions.contains(JELLYFIN) || !jellyfinOnTv()) return;
        final String base = Keys.radarrUrl(), key = Keys.radarr();
        final int id = p.id;
        DOWNLOADS.execute(() -> {
            boolean has;
            try {
                // Radarr notices a deleted file only at its next disk scan; Jellyfin at once, and Jellyfin is what plays it
                has = JellyfinUser.on() ? Jellyfin.find(Keys.jellyfinUrl(), Keys.jellyfin(), Keys.jellyfinUser(), p.kind, id, p.imdbId, p.title == null ? "" : p.title, p.year) != null
                        : Radarr.library(base, key, id).hasFile;
            } catch (Throwable t) {
                has = false;
            }
            if (!has) return;
            handler.post(() -> {
                if (!infoOpen || infoPick != p || infoActions.contains(JELLYFIN) || infoActions.size() >= INFO_MAX) return;
                String focused = infoIndex >= 0 && infoIndex < infoActions.size() ? infoActions.get(infoIndex) : null;
                int dl = infoActions.indexOf(DOWNLOAD);
                if (dl >= 0) {   // you have it: Download goes last
                    infoActions.remove(dl);
                    infoItems.remove(dl);
                    infoActions.add(DOWNLOAD);
                    infoItems.add(null);
                }
                infoActions.add(0, JELLYFIN);   // your own copy: first, and the focus while it's still on the first entry
                infoItems.add(0, HomeApps.serviceByPackage(getContext(), JELLYFIN_PKG, "Jellyfin"));
                if (focused != null && infoIndex > 0) infoIndex = infoActions.indexOf(focused);   // the focus stays on its entry
                layoutInfoPills();
                for (Spring sp : infoFocus) sp.snap(0);
                aim(infoFocus, infoOnMore || relRow >= 0 || epIn || infoName >= 0 ? -1 : infoIndex, true);
                invalidateOverlays();
                wake();
            });
        });
    }

    private boolean jellyfinOnTv() {
        return HomeApps.launchIntent(activity.getPackageManager(), JELLYFIN_PKG) != null;
    }

    /** The title in Jellyfin's app: on its own page when Jellyfin's address and key are set, else the app. */
    private void openJellyfin(final Recs.Pick p, RectF from) {
        final RectF at = new RectF(from);
        final String base = Keys.jellyfinUrl(), key = Keys.jellyfin(), title = p.title == null ? "" : p.title;
        final int id = p.id, year = p.year;
        final String imdb = p.imdbId;
        if (p.jellyfin != null || !JellyfinUser.on()) {
            launchJellyfin(p.jellyfin, title, at);
            return;
        }
        DOWNLOADS.execute(() -> {
            String item;
            try {
                item = Jellyfin.find(base, key, Keys.jellyfinUser(), p.kind, id, imdb, title, year);
            } catch (Throwable t) {
                item = null;
            }
            final String found = item;
            handler.post(() -> {
                if (running && infoOpen && infoPick == p) launchJellyfin(found, title, at);
            });
        });
    }

    /** `item`: its id in Jellyfin, or null (searched there by its title). `from`: what was pressed, for the opening animation. */
    private void launchJellyfin(String item, String title, RectF from) {
        if (!jellyfinOnTv()) {
            showToast(Ui.tr("The Jellyfin app isn't on this TV"), NOTE_ERROR);
            return;
        }
        if (item != null || !title.isEmpty()) {
            // Jellyfin's StartupActivity opens an item's page from "ItemId", or its search from ACTION_SEARCH (0.20 source)
            Intent i = new Intent(item != null ? Intent.ACTION_MAIN : Intent.ACTION_SEARCH)
                    .setClassName(JELLYFIN_PKG, JELLYFIN_PKG + ".ui.startup.StartupActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            if (item != null) i.putExtra("ItemId", item);
            else i.putExtra(android.app.SearchManager.QUERY, title);
            try {
                activity.startActivity(i);
                return;
            } catch (RuntimeException e) {
                AppLog.w("jellyfin item: " + e.getClass().getSimpleName());
            }
        }
        if (!HomeApps.open(activity, HomeApps.app(JELLYFIN_PKG, "Jellyfin"), this, Math.round(from.left), Math.round(from.top),
                Math.round(from.width()), Math.round(from.height()))) showToast(Ui.trf("Couldn't open {app}.", "app", "Jellyfin"), NOTE_ERROR);
    }

    private void closeInfo() {
        infoQ = null;
        infoBack.clear();
        relOpening = null;
        if (dlOpen) closeDownload(true);
        epOpen = epIn = epOnChip = false;
        epPan.target = 0;
        epView.target = 0;
        infoOpen = false;
        info.target = 0;
        aim(infoFocus, -1, false);
        click.move();
        wake();
        spoken.focusMoved();
    }

    // MARK: - Info page: its collection and more like it, under the tiles

    /** The rows' texts (once, when they come or the page opens: nothing is built per frame). */
    private void layoutRel() {
        Recs.InfoRows r = infoRel;
        Recs.Pick p = infoPick;
        relPicks[0].clear();
        relPicks[1].clear();
        if (r != null && p != null && rTitle != null) {
            int here = -1;
            for (int i = 0; i < r.parts.size(); i++) if (r.parts.get(i).id == p.id) here = i;
            int from = Math.max(0, Math.min(here - REL_MAX / 2, r.parts.size() - REL_MAX));   // a long series: the films around this one
            for (int i = from; i < r.parts.size() && relPicks[0].size() < REL_MAX; i++) relPicks[0].add(r.parts.get(i));
            for (int i = 0; i < r.more.size() && i < REL_MAX; i++) relPicks[1].add(r.more.get(i));
            long now = System.currentTimeMillis();
            for (int row = 0; row < 2; row++) {
                List<Recs.Pick> list = relPicks[row];
                for (int i = 0; i < list.size(); i++) {
                    Recs.Pick q = list.get(i);
                    relTitles[row][i] = TextUtils.ellipsize(q.title == null ? "" : q.title, rTitle, R_W * k, TextUtils.TruncateAt.END).toString();
                    String sub = q.releasedAt > now ? Ui.trf("Coming {date}", "date", shortDate(q.releasedAt))
                            : q.year > 0 ? String.valueOf(q.year) : "";
                    if (q.releasedAt <= now && !q.starText.isEmpty()) sub = sub.isEmpty() ? q.starText : sub + " · " + q.starText;
                    // A poster is narrow: the date alone, not into the next card's line. The row's last card has room to its right
                    // (the screen's edge is 68 px from it when the row is longer than the screen).
                    float room = (R_W + (i < list.size() - 1 ? 0 : list.size() < 9 ? R_GAP + R_W : 48)) * k;
                    if (q.releasedAt > now && rSub.measureText(sub) > room) sub = shortDate(q.releasedAt);
                    relSubs[row][i] = cut(sub, rSub, room);
                    relTags[row][i] = row != 0 ? null : q.id == p.id ? Ui.tr("You're here") : epOn ? seenTag(q) : r.franchise ? null : Ui.trf("Part {n}", "n", from + i + 1);   // a franchise's films have no number: their year is under the name
                    if (i < 9) recs.thumb(q, true);   // the first ones on screen: ready before Down slides them in
                }
            }
        }
        // the collection's row starts on a film other than this one (OK on "You're here" does nothing)
        if (relRow < 0) relIndex[0] = relPicks[0].size() > 1 && p != null && relPicks[0].get(0).id == p.id ? 1 : 0;
        relCollection = r == null || relPicks[0].isEmpty() ? "" : r.collection;
        relHead[0] = epOn || (r != null && r.franchise) ? Ui.tr("In this franchise") : Ui.tr("In this collection");
        relHead[1] = Ui.tr("More like this");
        for (int i = 0; i < 2; i++) relHeadW[i] = rHead == null ? 0 : rHead.measureText(relHead[i]);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 2; i++) if (!relPicks[i].isEmpty()) names.add(relHead[i]);
        relHint = String.join(" · ", names);
        relCrumb = p == null || p.title == null || rCrumb == null ? "" : TextUtils.ellipsize(p.title, rCrumb, (CONTENT_R - MARGIN) * k, TextUtils.TruncateAt.END).toString();
    }

    private boolean relAny() {
        return !relPicks[0].isEmpty() || !relPicks[1].isEmpty();
    }

    /** A franchise's series you watched: rated on TMDB, or some of its episodes marked; null otherwise. */
    private String seenTag(Recs.Pick q) {
        if (Account.seen(getContext()).contains(Recs.key(q))) return Ui.tr("Watched");
        int n = recs.watched().count(q.id);
        return n > 0 ? Ui.trf("{n} watched", "n", n) : null;
    }

    /** Where row `row`'s cards start on the page (the second moves up when there is no collection). */
    private float relTop(int row) {
        return (R_TOP + (row == 1 && !relPicks[0].isEmpty() ? R_STEP : 0)) * k;
    }

    /** How many cards a row has moved over: the focused one stays second from the left, the row's end stays at the edge. */
    private float relShift(int row) {
        int visible = (int) ((1920 - MARGIN) / (R_W + R_GAP));
        return Math.max(0, Math.min(relIndex[row] - 1, relPicks[row].size() - visible));
    }

    private void aimRel(boolean snap) {
        for (int row = 0; row < 2; row++) {
            aim(relFocus[row], row == relRow ? relIndex[row] : -1, snap);
            relSlide[row].target = relShift(row);
            if (snap) relSlide[row].snap(relSlide[row].target);
        }
    }

    private void enterRel(int row) {
        relRow = row;
        infoScroll.target = 1;
        aim(infoFocus, -1, false);
        aimRel(false);
        click.move();
        announceForAccessibility(relHead[row] + ". " + relTitles[row][relIndex[row]]);
        infoLayer.invalidate();
        wake();
    }

    private void leaveRel() {
        relRow = -1;
        relOpening = null;
        infoScroll.target = 0;
        aimRel(false);
        aim(infoFocus, infoIndex, false);
        click.move();
        announceForAccessibility(infoLabel(infoIndex));
        infoLayer.invalidate();
        wake();
    }

    private boolean relKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    int n = relPicks[relRow].size(), next = relIndex[relRow] + (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    // A new press past an end goes round to the other end; a held key stops there (as the episodes' list).
                    if (n > 1 && e.getRepeatCount() == 0) next = (next + n) % n;
                    if (next >= 0 && next < n) {
                        relIndex[relRow] = next;
                        relOpening = null;
                        aimRel(false);
                        click.move();
                        announceForAccessibility(relTitles[relRow][next]);
                        infoLayer.invalidate();
                        wake();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    boolean up = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP;
                    if (up && relRow == 1 && !relPicks[0].isEmpty()) switchRel(0);
                    else if (!up && relRow == 0 && !relPicks[1].isEmpty()) switchRel(1);
                    else if (up && e.getRepeatCount() == 0) {
                        leaveRel();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) leaveRel();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0 && !okDown) menuOkDown = true;
                } else {
                    if (okDown) okDown = okHeld = false;
                    else if (menuOkDown && !e.isCanceled()) relAct();
                    menuOkDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    /** Up or down between the two rows: the card nearest the one left (by its place on the screen). */
    private void switchRel(int row) {
        float x = relIndex[relRow] - relShift(relRow);
        relRow = row;
        relIndex[row] = Math.max(0, Math.min(relPicks[row].size() - 1, Math.round(relSlide[row].target + x)));   // that row as it was left
        relOpening = null;
        aimRel(false);
        click.move();
        announceForAccessibility(relHead[row] + ". " + relTitles[row][relIndex[row]]);
        infoLayer.invalidate();
        wake();
    }

    /** OK on a card: that title's page (its details first, when the tabs don't have them); Back comes here again. */
    private void relAct() {
        final Recs.Pick p = relPicks[relRow].get(relIndex[relRow]), from = infoPick;
        if (from != null && p.id == from.id && p.kind.equals(from.kind)) return;   // "You're here"
        if (relOpening == p) return;
        relOpening = p;
        click.open();
        infoLayer.invalidate();
        wake();
        recs.details(p, ready -> {
            if (!running || !infoOpen || relOpening != p || infoPick != from) return;   // moved on meanwhile
            relOpening = null;
            if (ready == null) {
                showToast(Ui.tr("Couldn't load this title."), NOTE_ERROR);
                infoLayer.invalidate();
                return;
            }
            infoBack.add(new InfoBack(from, relRow, relIndex[relRow], infoInRow));
            if (infoBack.size() > INFO_BACK_MAX) infoBack.remove(0);
            openInfo(ready, ready != p);   // the tabs' own copy: it is in a row
        });
    }

    /** Back on a page reached from the rows: the page before, slid up on the card it was left from. */
    private void infoGoBack() {
        InfoBack b = infoBack.remove(infoBack.size() - 1);
        openInfo(b.pick, b.inRow);
        if (b.row < 0 || b.row > 1 || b.index >= relPicks[b.row].size()) return;   // its rows aren't in (yet): the top of the page
        relRow = b.row;
        relIndex[b.row] = b.index;
        infoScroll.snap(1);
        aim(infoFocus, -1, true);
        aimRel(true);
        invalidateOverlays();
    }

    // MARK: - Info page, a series: its episodes (a list over the page, the seasons beside it) and an episode's panel

    private boolean epAny() {
        return epOn && !eps.isEmpty();
    }

    /** The series' seasons once its rows are in, the one to show (the first you haven't finished), and its episodes once they are in. */
    private void loadEpisodes() {
        Recs.Pick p = infoPick;
        if (!epOn || p == null || infoRel == null || !eps.isEmpty() || epNone) return;
        if (epSeason < 0) {
            epSeasons = infoRel.seasons;
            if (epSeasons.isEmpty()) {   // TMDB lists none: no list (and the first row is "In this collection")
                epOn = false;
                layoutRel();
                aimRel(true);
                return;
            }
            int[] numbers = new int[epSeasons.size()], counts = new int[epSeasons.size()];
            for (int i = 0; i < numbers.length; i++) {
                numbers[i] = epSeasons.get(i).number;
                counts[i] = epSeasons.get(i).count;
            }
            epSeason = recs.watched().season(p.id, numbers, counts);
            for (int i = 0; i < numbers.length; i++) if (numbers[i] == epWant / 10000) epSeason = i;
        }
        List<Recs.Episode> list = recs.episodes(p, epSeasons.get(epSeason).number);
        if (list != null) {
            eps = list;
            epNone = list.isEmpty();
            epFocus = new Spring[list.size()];
            for (int i = 0; i < epFocus.length; i++) epFocus[i] = new Spring(0.26f, 0.85f, 0);
        }
        layoutEpisodes();
        if (list != null) {
            epIndex = Math.max(0, epNext >= 0 ? epNext : eps.size() - 1);   // on your next episode
            aimEp(true);
            showWanted();
            spoken.focusMoved();
        }
    }

    /** The page just opened goes on to this episode. */
    private void wantEpisode(int code) {
        epWant = code;
        epSeason = -1;
        eps = new ArrayList<>();
        epFocus = new Spring[0];
        epNone = false;
        loadEpisodes();
    }

    /** Its season is in: the list on it with its panel, unless you have moved on the page meanwhile. */
    private void showWanted() {
        int want = epWant, at = -1;
        epWant = 0;
        if (want == 0) return;
        for (int i = 0; i < eps.size(); i++) if (eps.get(i).season == want / 10000 && eps.get(i).number == want % 10000) at = i;
        if (at < 0 || !infoOpen || epIn || relRow >= 0 || infoName >= 0 || infoIndex != 0 || dlOpen || menuOpen) return;
        epIndex = at;
        enterEp();
        if (eps.get(at).out()) openEpisode();
    }

    /** The row's texts, the pill's and which episodes you watched (when they come and after every mark: nothing is built per frame). */
    private void layoutEpisodes() {
        Recs.Pick p = infoPick;
        if (p == null || rTitle == null) return;
        Episodes seen = recs.watched();
        int n = eps.size(), watched = 0, out = 0;
        float textW = (1920 - MARGIN - EL_X - E_W - 36) * k;
        epSeasonNames = new String[epSeasons.size()];
        epSeasonNotes = new String[epSeasons.size()];
        for (int i = 0; i < epSeasonNames.length; i++) {
            Recs.Season s = epSeasons.get(i);
            epSeasonNames[i] = cut(s.name.isEmpty() ? Ui.trf("Season {n}", "n", s.number) : s.name, iChip, (EL_X - MARGIN - 120) * k);
            int done = Math.min(s.count, seen.count(p.id, s.number));
            epSeasonNotes[i] = (done > 0 ? Ui.trf("{seen} of {out} watched", "seen", done, "out", s.count)
                    : Ui.plural("plural|one:{n} episode|other:{n} episodes", s.count)) + (s.year.isEmpty() ? "" : " · " + s.year);
        }
        if (epNames.length != n) {
            epOver = new StaticLayout[n];
            epNames = new String[n];
            epFull = new String[n];
            epSubs = new String[n];
            epSeen = new boolean[n];
            epPart = new float[n];
        }
        epNext = -1;
        Recs.Episode coming = null;
        for (int i = 0; i < n; i++) {
            Recs.Episode e = eps.get(i);
            epSeen[i] = seen.seen(p.id, e.season, e.number);
            if (epSeen[i]) watched++;
            else if (epNext < 0) epNext = i;
            if (e.out()) out++;
            else if (coming == null) coming = e;
            epFull[i] = e.number + " · " + e.name;
            epNames[i] = cut(e.name.isEmpty() ? epFull[i] : e.name, rHead, textW);
            epSubs[i] = Ui.trf("S{s} E{e}", "s", e.season, "e", e.number) + " · "
                    + (e.out() ? (e.airedAt > 0 ? shortDate(e.airedAt) + (e.runtime > 0 ? " · " : "") : "") + (e.runtime > 0 ? Ui.trf("{n} min", "n", e.runtime) : "")
                    : e.airedAt > 0 ? Ui.trf("Coming {date}", "date", shortDate(e.airedAt)) : Ui.tr("No date yet"));
            EpisodePlays.Play play = epSeen[i] ? null : series.play(p.id, e.season, e.number);
            epPart[i] = play == null ? 0 : play.part();
            if (epPart[i] > 0) epSubs[i] += " · " + span(play.duration - play.position, true);
            epOver[i] = e.overview.isEmpty() ? null : foldWords(e.overview, ePanBody, Math.max(1, Math.round(textW)), 2, 0);
        }
        int[] last = seen.last(p.id);   // the one you last opened: Continue goes on from it (after it, once it is marked)
        for (int i = 0; last != null && i < n; i++) {
            if (eps.get(i).season != last[0] || eps.get(i).number != last[1]) continue;
            for (int j = n - 1; j >= i; j--) if (!epSeen[j]) epNext = j;   // none left after it: the first you haven't watched, as without it
            break;
        }
        Recs.Season se = epSeason >= 0 && epSeason < epSeasons.size() ? epSeasons.get(epSeason) : null;
        epHead = Ui.tr("Episodes");
        epChipText = se == null ? "" : se.name.isEmpty() ? Ui.trf("Season {n}", "n", se.number) : se.name;
        epNextTag = Ui.tr("Next");
        if (n == 0) {
            epHeadNote = epNone ? Ui.tr("No episodes yet") : se != null && recs.episodesFailed(p, se.number) ? Ui.tr("Couldn't load the episodes") : "";
            epPill = Ui.tr("Play");
        } else {
            epHeadNote = Ui.trf("{seen} of {out} watched", "seen", watched, "out", out);
            if (coming != null && coming.airedAt > 0) epHeadNote += " · " + Ui.trf("Episode {n} on {date}", "n", coming.number, "date", shortDate(coming.airedAt));
            Recs.Episode next = epNext < 0 ? null : eps.get(epNext);
            epPill = next == null ? Ui.tr("All watched")
                    : !next.out() ? (next.airedAt > 0 ? Ui.trf("E{e} on {date}", "e", next.number, "date", shortDate(next.airedAt)) : Ui.tr("All watched"))
                    : watched > 0 || last != null || epPart[epNext] > 0 ? Ui.trf("Continue S{s} · E{e}", "s", next.season, "e", next.number)
                    : Ui.trf("Play S{s} · E{e}", "s", next.season, "e", next.number);
            if (next != null && next.out() && epPart[epNext] > 0) {
                EpisodePlays.Play play = series.play(p.id, next.season, next.number);
                if (play != null) epPill += " · " + span(play.duration - play.position, true);
            }
        }
        layoutInfoPills();   // the pill's label grew or shrank
    }

    private void aimEp(boolean snap) {
        aim(epFocus, epIn && !epOnChip ? epIndex : -1, snap);
        epChip.target = epIn && epOnChip ? 1 : 0;
        epSlide.target = Math.max(0, Math.min(epIndex - 1, eps.size() - EL_ROWS));   // the focused one second from the top, the season's end at the foot
        if (snap) {
            epSlide.snap(epSlide.target);
            epChip.snap(epChip.target);
        }
    }

    /** The list opens over the page, on the episode it was left on (the first time: your next one). */
    private void enterEp() {
        relRow = -1;
        relOpening = null;
        epIn = true;
        epOnChip = false;
        epSeasonAt = Math.max(0, epSeason);
        epView.target = 1;
        aim(infoFocus, -1, false);
        aimEp(true);
        click.open();
        announceForAccessibility(epHead + (epIndex < epFull.length ? ". " + epFull[epIndex] : ""));
        invalidateOverlays();
        wake();
        spoken.focusMoved();
    }

    private void leaveEp() {
        epIn = epOnChip = false;
        epView.target = 0;
        aimEp(false);
        aim(infoFocus, infoIndex, false);
        click.move();
        announceForAccessibility(infoLabel(infoIndex));
        invalidateOverlays();
        wake();
        spoken.focusMoved();
    }

    private boolean epKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    int d = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1, n = epOnChip ? epSeasons.size() : eps.size();
                    int next = (epOnChip ? epSeasonAt : epIndex) + d;
                    // A new press past an end goes round to the other end; a held key stops there.
                    if (n > 1 && e.getRepeatCount() == 0) next = (next + n) % n;
                    if (next >= 0 && next < n) {
                        if (epOnChip) epSeasonAt = next; else epIndex = next;
                        aimEp(false);
                        click.move();
                        announceForAccessibility(epOnChip ? epSeasonNames[next] : epFull[next]);
                        if (epOnChip) {   // its episodes come as the focus moves; a held key asks only for the season it stops on
                            removeCallbacks(seasonShow);
                            if (e.getRepeatCount() == 0) showSeason(); else postDelayed(seasonShow, 300);
                        }
                        epLayer.invalidate();
                        wake();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && e.getRepeatCount() == 0) {
                    boolean left = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT;
                    if (left && !epOnChip && epSeasons.size() > 1) {   // to the seasons, on the one shown
                        epOnChip = true;
                        epSeasonAt = Math.max(0, epSeason);
                        aimEp(false);
                        click.move();
                        announceForAccessibility(epSeasonNames[epSeasonAt]);
                        epLayer.invalidate();
                        wake();
                    } else if (!left && epOnChip) {
                        pickSeason();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) leaveEp();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0 && !okDown) menuOkDown = true;
                } else {
                    if (okDown) okDown = okHeld = false;
                    else if (menuOkDown && !e.isCanceled() && spoken.keyClick()) epListAct();
                    menuOkDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    /** OK in the list. */
    private void epListAct() {
        if (epOnChip) pickSeason(); else if (epIndex < eps.size()) openEpisode();
    }

    private final Runnable seasonShow = this::showSeason;

    /** The season under the focus becomes the one shown: its episodes load in place. */
    private void showSeason() {
        removeCallbacks(seasonShow);
        if (!epIn || epSeasonAt == epSeason || epSeasonAt >= epSeasons.size()) return;
        epSeason = epSeasonAt;
        eps = new ArrayList<>();
        epFocus = new Spring[0];
        epNone = false;
        epIndex = 0;
        layoutEpisodes();
        loadEpisodes();
        aimEp(true);
        invalidateOverlays();
        wake();
    }

    /** OK or Right on a season: the focus goes over to its episodes. */
    private void pickSeason() {
        epOnChip = false;
        showSeason();
        aimEp(true);
        click.open();
        announceForAccessibility(epChipText);
        invalidateOverlays();
        wake();
        spoken.focusMoved();
    }

    private void openEpisode() {
        epOpen = true;
        epPan.target = 1;
        epAct = 0;
        fillEpisode();
        aim(epActFocus, epAct, true);
        click.open();
        Recs.Episode e = eps.get(epIndex);
        announceForAccessibility(epFull[epIndex] + ". " + epMeta + ". " + e.overview + (epLabels.isEmpty() ? "" : ". " + epLabels.get(0)));
        epLayer.invalidate();
        wake();
        spoken.focusMoved();
    }

    private void closeEpisode() {
        epOpen = false;
        epPan.target = 0;
        click.move();
        announceForAccessibility(epFull[epIndex]);
        epLayer.invalidate();
        wake();
        spoken.focusMoved();
    }

    /** The panel's texts and what it offers: an episode that is out plays and takes a mark; one to come, a reminder. */
    private void fillEpisode() {
        Recs.Pick p = infoPick;
        Recs.Episode e = eps.get(epIndex);
        float width = (EP_W - 120) * k;
        epKicker = Ui.trf("Season {s} · Episode {e}", "s", e.season, "e", e.number).toUpperCase(Ui.locale());
        epTitle = cut(e.name, rCrumb, width);
        List<String> meta = new ArrayList<>();
        if (e.airedAt > 0) meta.add(shortDate(e.airedAt));
        if (!e.out()) meta.add(Ui.tr("Not out yet"));
        else if (e.runtime > 0) meta.add(Ui.trf("{n} min", "n", e.runtime));
        if (e.out() && e.score > 0) meta.add("★ " + String.format(Ui.locale(), "%.1f", e.score));
        epMeta = String.join(" · ", meta);
        epBody = foldWords(e.overview.isEmpty() ? Ui.tr("No description yet.") : e.overview, ePanBody, Math.max(1, Math.round(width)), 4, 0);
        epBtnTop = 599 * k + epBody.getHeight() + 26 * k;
        epLayer.invalidate();
        epActions.clear();
        epLabels.clear();
        epNotes.clear();
        if (!e.out()) {
            if (e.airedAt > 0) epAdd(E_REMIND, Ui.tr("Remind me"), shortDate(e.airedAt));
        } else {
            if (p.imdbId != null && stremioOnTv()) epAdd(E_STREMIO, Ui.trf("Play in {app}", "app", "Stremio"), Ui.tr("this episode"));
            if (p.pkg != null) {   // the first of its services with a link to this very episode; else the series' page (Netflix has no other)
                Map<String, String> links = recs.episodeLinks(p);
                epApp = p.app;
                epLink = null;
                for (int i = -1; links != null && epLink == null && i < p.alts.size(); i++) {
                    String app = i < 0 ? p.app : p.alts.get(i)[0];
                    epLink = links.get(e.season + ":" + e.number + ":" + app);
                    if (epLink != null) epApp = app;
                }
                // No link to it on a service whose other episodes have one: that service doesn't have this episode
                // (Rick and Morty's ninth season isn't on Netflix). The series' page then, on one we know no episodes of.
                for (int i = -1; links != null && epLink == null && i < p.alts.size(); i++) {
                    epApp = i < 0 ? p.app : p.alts.get(i)[0];
                    boolean listed = false;
                    for (String key : links.keySet()) listed |= key.endsWith(":" + epApp);
                    if (!listed) break;
                    epApp = null;
                }
                String name = epApp == null ? null : Recs.SERVICE_NAME.get(epApp);
                if (name == null) name = epApp;
                if (epLink != null) epAdd(E_APP, Ui.trf("Play in {app}", "app", name), Ui.tr("this episode"));
                else if (epApp != null) epAdd(E_APP, Ui.trf("Open in {app}", "app", name), Ui.tr("the series"));
            }
            epAdd(E_MARK, epSeen[epIndex] ? Ui.tr("Mark as not watched") : Ui.tr("Mark as watched"), "");
            epAdd(E_UPTO, Ui.tr("Watched up to here"), e.number > 1 ? "E1 – E" + e.number : "");
        }
        epAct = Math.max(0, Math.min(epAct, epActions.size() - 1));
    }

    private void epAdd(String action, String label, String note) {
        if (epActions.size() >= epActFocus.length) return;
        epActions.add(action);
        epLabels.add(label);
        epNotes.add(note);
    }

    private boolean episodeKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    int to = epAct + (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                    if (to >= 0 && to < epActions.size()) {
                        epAct = to;
                        aim(epActFocus, epAct, false);
                        click.move();
                        announceForAccessibility(epLabels.get(to));
                        epLayer.invalidate();
                        wake();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) closeEpisode();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0 && !okDown) menuOkDown = true;
                } else {
                    if (okDown) okDown = okHeld = false;
                    else if (menuOkDown && !e.isCanceled() && spoken.keyClick()) episodeAct();
                    menuOkDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    private void episodeAct() {
        if (epAct >= epActions.size() || epIndex >= eps.size()) return;
        Recs.Pick p = infoPick;
        Recs.Episode e = eps.get(epIndex);
        String a = epActions.get(epAct);
        float left = w - (EP_W - 60) * k, top = epBtnTop + epAct * E_BTN_STEP * k;
        int x = Math.round(left), y = Math.round(top), bw = Math.round((EP_W - 120) * k), bh = Math.round(E_BTN * k);
        click.open();
        if (a.equals(E_STREMIO) || a.equals(E_APP)) {   // opened: the page's first pill goes on from here
            recs.watched().opened(p.id, e.season, e.number, System.currentTimeMillis());
            recs.watchedChanged();
            layoutEpisodes();
        }
        if (a.equals(E_STREMIO)) {   // Stremio takes the episode itself: tt…:season:episode
            String uri = "stremio:///detail/series/" + p.imdbId + "/" + p.imdbId + ":" + e.season + ":" + e.number;
            Watching.launched(getContext(), p, STREMIO, uri);
            if (!HomeApps.open(activity, HomeApps.app(STREMIO, "Stremio", uri), this, x, y, bw, bh)) showToast(Ui.trf("Couldn't open {app}.", "app", "Stremio"), NOTE_ERROR);
            return;
        }
        if (a.equals(E_APP)) {
            String link = epLink != null ? epLink : p.linkOf(epApp);
            Watching.launched(getContext(), p, p.pkgOf(epApp), link);
            HomeApps.Item it = HomeApps.app(p.pkgOf(epApp), Recs.SERVICE_NAME.get(epApp), link);
            if (!HomeApps.open(activity, it, this, x, y, bw, bh)) showToast(Ui.trf("Couldn't open {app}.", "app", it.label), NOTE_ERROR);
            return;
        }
        if (a.equals(E_REMIND)) {
            remind(Recs.key(p), p.title, e.airedAt);
            showToast(Ui.tr("Reminder set"), NOTE_DONE);
            return;
        }
        Episodes seen = recs.watched();
        if (a.equals(E_UPTO)) {
            seen.upTo(p.id, e.season, e.number);
            showToast(Ui.trf("Watched up to episode {n}", "n", e.number), NOTE_DONE);
        } else {
            boolean on = !epSeen[epIndex];
            seen.set(p.id, e.season, e.number, on);
            showToast(on ? Ui.trf("Watched · episode {n}", "n", e.number) : Ui.trf("Episode {n} is not watched", "n", e.number), on ? NOTE_DONE : NOTE_INFO);
        }
        recs.watchedChanged();
        layoutEpisodes();
        fillEpisode();
        invalidateOverlays();
        wake();
        spoken.focusMoved();
    }

    /** A long-running show: the seasons' column follows the focus. */
    private float seasonTop(int i) {
        return (EL_TOP + (i - Math.max(0, epSeasonAt - 9)) * ES_STEP) * k;
    }

    /** The episodes' list, over the whole page: the series and how far you are, the seasons on the left, a row per episode. */
    private void drawEpisodeList(Canvas c) {
        float m = Ui.clamp(epView.value);
        if (m <= 0.001f || infoPick == null || rHead == null) return;
        int save = m < 0.999f ? c.saveLayerAlpha(0, 0, w, h, Math.round(255 * m)) : c.save();   // an offscreen copy only while it fades
        float left = MARGIN * k, x = EL_X * k, top = EL_TOP * k;
        fill.setShader(null);
        fill.setColor(0xFF0C0C0E);   // the episode panel's dark, whole: the page under it isn't drawn while the list is fully open
        c.drawRect(0, 0, w, h, fill);
        rCrumb.setAlpha(0xEB);   // drawInfoBg fades it with the slide
        c.drawText(relCrumb, left, 112 * k, rCrumb);
        c.drawText(epHeadNote.isEmpty() ? epHead : epHead + " · " + epHeadNote, left, 160 * k, rHeadNote);
        // The seasons: the one shown on a faint pill, the one in focus white
        float sh = ES_H * k, sw = (EL_X - MARGIN - 70) * k, sf = Ui.clamp(epChip.value);
        for (int i = 0; i < epSeasonNames.length; i++) {
            float y = seasonTop(i), f = i == epSeasonAt ? sf : 0;
            if (y + sh < top - 1 || y > h) continue;
            tmp.set(left, y, left + sw, y + sh);
            if (i == epSeason || f > 0.01f) {
                fill.setColor(Ui.alpha(0xFFFFFFFF, i == epSeason ? 0.12f + 0.88f * f : f));
                c.drawRoundRect(tmp, 24 * k, 24 * k, fill);
            }
            iChip.setColor(blend(i == epSeason ? 0xFFFFFFFF : 0x99FFFFFF, L_INK, f));
            c.drawText(epSeasonNames[i], left + 26 * k, y + 32 * k, iChip);
            rSub.setColor(blend(0x80FFFFFF, 0x99000000, f));
            c.drawText(epSeasonNotes[i], left + 26 * k, y + 59 * k, rSub);   // how many episodes, and the year
        }
        rSub.setColor(0x80FFFFFF);
        iChip.setColor(0xFFFFFFFF);
        c.clipRect(x - 40 * k, top - 40 * k, w, h);
        if (eps.isEmpty()) {
            if (epHeadNote.isEmpty()) {   // still coming: their places
                fill.setColor(0xFF2C2C2E);
                for (int i = 0; i < EL_ROWS; i++) {
                    cell.set(x, top + i * EL_STEP * k, x + E_W * k, top + i * EL_STEP * k + E_H * k);
                    c.drawRoundRect(cell, 16 * k, 16 * k, fill);
                }
            }
        } else {
            float shift = epSlide.value * EL_STEP * k;
            for (int i = 0; i < eps.size() && i < epFocus.length; i++) {
                float y = top + i * EL_STEP * k - shift;
                if (y > h || y + EL_STEP * k < 0) continue;
                relCell.set(x, y, x + E_W * k, y + E_H * k);
                drawEpRow(c, i, eps.get(i), relCell);
            }
        }
        c.restoreToCount(save);
    }

    /** An episode's row: its picture (a check once watched, "Next" where you go on, dimmed when not out), then its name, when it aired and what happens. */
    private void drawEpRow(Canvas c, int i, Recs.Episode e, RectF still) {
        float f = Ui.clamp(epFocus[i].value), cr = 16 * k, tx = still.right + 36 * k;
        fill.setShader(null);
        if (f > 0.01f) {   // the row under the focus: a faint sheet behind it, the ring on its picture
            tmp.set(still.left - 18 * k, still.top - 18 * k, w - (MARGIN - 18) * k, still.bottom + 18 * k);
            fill.setColor(Ui.alpha(0xFFFFFFFF, 0.1f * f));
            c.drawRoundRect(tmp, 26 * k, 26 * k, fill);
        }
        Recs.Thumb t = e.still == null ? null : recs.thumb(e.still);
        if (t != null) {
            roundImageCover(c, t.bitmap, t.shader, still, cr);
        } else {
            fill.setColor(0xFF2C2C2E);
            c.drawRoundRect(still, cr, cr, fill);
        }
        boolean out = e.out();
        if (!out) {   // to come: its picture dimmed (the line beside it says when)
            fill.setColor(0x99000000);
            c.drawRoundRect(still, cr, cr, fill);
        }
        if (epPart[i] > 0) {   // how far you got: a thin bar at the picture's foot
            float bh = 5 * k, by = still.bottom - 14 * k - bh;
            tmp.set(still.left + 14 * k, by, still.right - 14 * k, by + bh);
            fill.setColor(0x99000000);
            c.drawRoundRect(tmp, bh / 2, bh / 2, fill);
            fill.setColor(0xF7FFFFFF);
            tmp.right = tmp.left + Math.max(bh, tmp.width() * epPart[i]);
            c.drawRoundRect(tmp, bh / 2, bh / 2, fill);
        }
        border.setColor(0x14FFFFFF);
        c.drawRoundRect(still, cr, cr, border);
        drawFocusRing(c, still, cr, f);
        if (epSeen[i]) {   // watched: a green check in the corner
            float bx = still.right - 28 * k, by = still.top + 28 * k;
            fill.setColor(GIVEN);
            c.drawCircle(bx, by, 17 * k, fill);
            Symbols.draw(getContext(), c, "check", bx, by, 20 * k, 0xFF000000);
        } else if (i == epNext && out) {   // where you go on
            float th = 32 * k, tw = rTag.measureText(epNextTag) + 24 * k;
            tmp.set(still.left + 12 * k, still.top + 12 * k, still.left + 12 * k + tw, still.top + 12 * k + th);
            fill.setColor(0xEBFFFFFF);
            c.drawRoundRect(tmp, th / 2, th / 2, fill);
            rTag.setColor(L_INK);
            c.drawText(epNextTag, tmp.left + 12 * k, tmp.centerY() + Ui.halfCap(rTag), rTag);
        }
        rHead.setAlpha(out ? 255 : 0x99);
        c.drawText(epNames[i], tx, still.top + 38 * k, rHead);
        rHead.setAlpha(255);
        c.drawText(epSubs[i], tx, still.top + 78 * k, rHeadNote);
        if (epOver[i] != null) {
            c.save();
            c.translate(tx, still.top + 98 * k);
            epOver[i].draw(c);
            c.restore();
        }
    }

    /** The focused episode's panel, over the page's right side: its picture, the words, then what OK can do. */
    private void drawEpisode(Canvas c) {
        float m = Ui.clamp(epPan.value);
        if (m <= 0.001f || epIndex >= eps.size() || epBody == null) return;
        Recs.Episode e = eps.get(epIndex);
        float left = w - EP_W * k * m, x = left + 60 * k, width = (EP_W - 120) * k;
        fill.setShader(null);
        fill.setColor(0xF50C0C0E);
        c.drawRect(left, 0, w + EP_W * k, h, fill);
        fill.setColor(0x1FFFFFFF);
        c.drawRect(left, 0, left + 1.5f * k, h, fill);   // a hairline where it meets the page
        tmp.set(x, 70 * k, x + width, 430 * k);
        Recs.Thumb t = e.still == null ? null : recs.thumb(e.still);
        if (t != null) {
            roundImageCover(c, t.bitmap, t.shader, tmp, 16 * k);
        } else {
            fill.setColor(0xFF2C2C2E);
            c.drawRoundRect(tmp, 16 * k, 16 * k, fill);
        }
        c.drawText(epKicker, x, 480 * k, iCredLabel);
        rCrumb.setAlpha(0xEB);   // drawInfoBg fades it with the slide
        c.drawText(epTitle, x, 536 * k, rCrumb);
        c.drawText(epMeta, x, 577 * k, rHeadNote);
        c.save();
        c.translate(x, 599 * k);
        epBody.draw(c);
        c.restore();
        for (int i = 0; i < epActions.size(); i++) {   // the page's pills: a capsule, its symbol, white under the focus
            String a = epActions.get(i);
            float f = Ui.clamp(epActFocus[i].value), top = epBtnTop + i * E_BTN_STEP * k, rad = E_BTN * k / 2;
            tmp.set(x, top, x + width, top + E_BTN * k);
            fill.setColor(Ui.alpha(0xFFFFFFFF, 0.12f + 0.88f * f));
            c.drawRoundRect(tmp, rad, rad, fill);
            border.setColor(Ui.alpha(0xFFFFFFFF, 0.18f * (1 - f)));
            c.drawRoundRect(tmp, rad, rad, border);
            float icx = tmp.left + 22 * k + 14 * k, icy = tmp.centerY();
            boolean given = a.equals(E_MARK) && epSeen[epIndex];
            if (!a.equals(E_STREMIO) || !drawBrand(c, STREAM, icx, icy, 20 * k)) {
                Symbols.draw(getContext(), c, a.equals(E_REMIND) ? "bell" : a.equals(E_MARK) || a.equals(E_UPTO) ? "check" : "play",
                        icx, icy, 20 * k, given ? GIVEN : blend(0xFFFFFFFF, L_INK, f));
            }
            iChip.setColor(blend(0xFFFFFFFF, L_INK, f));
            c.drawText(epLabels.get(i), icx + 24 * k, icy + Ui.halfCap(iChip), iChip);
            String note = epNotes.get(i);
            if (!note.isEmpty()) {
                rSub.setColor(blend(0x80FFFFFF, 0x99000000, f));
                c.drawText(note, tmp.right - 24 * k - rSub.measureText(note), icy + Ui.halfCap(rSub), rSub);
                rSub.setColor(0x80FFFFFF);
            }
        }
        iChip.setColor(0xFFFFFFFF);
    }

    /** Under the tiles, while the page is at the top: what Down leads to. */
    private void drawRelHint(Canvas c) {
        float a = 0.6f * Ui.clamp(relIn.value);
        if (relHint.isEmpty() || a <= 0.001f) return;
        float left = MARGIN * k, cy = I_HINT_BASE * k - Ui.halfCap(rHeadNote);
        rim.setShader(null);
        rim.setStrokeWidth(3 * k);
        rim.setStrokeCap(Paint.Cap.ROUND);
        rim.setColor(Ui.alpha(0xFFFFFFFF, a));
        c.drawLine(left + 2 * k, cy - 4 * k, left + 11 * k, cy + 5 * k, rim);   // the tab's arrow: two strokes
        c.drawLine(left + 11 * k, cy + 5 * k, left + 20 * k, cy - 4 * k, rim);
        rim.setStrokeCap(Paint.Cap.BUTT);
        rim.setStrokeWidth(2.5f * k);
        rHeadNote.setAlpha(Math.round(255 * a));
        c.drawText(relHint, left + 36 * k, I_HINT_BASE * k, rHeadNote);
        rHeadNote.setAlpha(0x8C);
    }

    private void drawRelRows(Canvas c) {
        relShimmer = relRunning = false;   // set again below by a card still loading or a name running (cleared first: an early return must not leave them on)
        if (!relAny() || Ui.clamp(infoScroll.value) <= 0.001f) return;   // below the screen until the page slides up
        float left = MARGIN * k, step = (R_W + R_GAP) * k;
        for (int row = 0; row < 2; row++) {
            List<Recs.Pick> list = relPicks[row];
            if (list.isEmpty()) continue;
            float top = relTop(row), base = top - 48 * k;   // clear of the focused card: it grows 6 px, rises 12 and its ring adds 9
            c.drawText(relHead[row], left, base, rHead);
            if (row == 0 && !relCollection.isEmpty()) c.drawText(relCollection, left + relHeadW[0] + 16 * k, base, rHeadNote);
            float shift = relSlide[row].value * step;
            for (int i = 0; i < list.size(); i++) {
                float x = left + i * step - shift;
                if (x > w || x + step < 0) continue;
                relCell.set(x, top, x + R_W * k, top + R_H * k);
                drawRelCard(c, row, i, list.get(i), relCell);
            }
        }
    }

    private void drawRelCard(Canvas c, int row, int i, Recs.Pick p, RectF base) {
        float f = Ui.clamp(relFocus[row][i].value), s = 1 + 0.06f * f;
        float cx = base.centerX(), cy = base.centerY() - 12 * k * f;
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float cr = 18 * k * s;
        if (f > 0.01f) liftShadow(c, cell, cr, f, f, 1);   // only under the focus: at rest it is black on a dimmed photo, unseen, and two blurs a card
        Recs.Thumb t = recs.thumb(p, true);
        if (t != null) {
            roundImageCover(c, t.bitmap, t.shader, cell, cr);
        } else {   // its picture still coming (or none): the title on a dark card, as Search does
            fill.setShader(null);
            fill.setColor(0xFF2C2C2E);
            c.drawRoundRect(cell, cr, cr, fill);
        }
        border.setColor(0x14FFFFFF);
        c.drawRoundRect(cell, cr, cr, border);
        if (p == relOpening) {   // its details are loading
            sweep(c, cell, cr, 0.14f);
            relShimmer = true;
        }
        drawFocusRing(c, cell, cr, f);
        String tag = relTags[row][i];
        if (tag != null) {   // "Part 2", or "You're here" in white
            boolean here = infoPick != null && p.id == infoPick.id;
            float th = 32 * k, tw = rTag.measureText(tag) + 24 * k;
            tmp.set(cell.left + 14 * k, cell.top + 14 * k, cell.left + 14 * k + tw, cell.top + 14 * k + th);
            fill.setShader(null);
            fill.setColor(here ? 0xEBFFFFFF : 0xA6000000);
            c.drawRoundRect(tmp, th / 2, th / 2, fill);
            rTag.setColor(here ? L_INK : 0xFFFFFFFF);
            c.drawText(tag, tmp.left + 12 * k, tmp.centerY() + Ui.halfCap(rTag), rTag);
        }
        rTitle.setColor(blend(0xD9FFFFFF, 0xFFFFFFFF, f));
        relRunning |= drawName(c, p.title, relTitles[row][i], base.left, base.bottom + 40 * k, base.width(), rTitle, f);
        if (!relSubs[row][i].isEmpty()) c.drawText(relSubs[row][i], base.left, base.bottom + 70 * k, rSub);   // 64 px clear above the next row's heading
    }

    /**
     * A card's name under it: cut short with "…" at rest; under the focused card a name too long for it runs past,
     * right to left, again and again (after a second's rest, 60 px a second, a gap before it comes around).
     * True while it runs: the caller keeps the frames coming.
     */
    private boolean drawName(Canvas c, String full, String cut, float x, float base, float width, TextPaint paint, float f) {
        if (f < 0.99f || full == null || full.equals(cut)) {
            if (full != null && full.equals(runText)) runText = null;   // it left the focus: the next run starts from the beginning
            c.drawText(cut, x, base, paint);
            return false;
        }
        long now = SystemClock.uptimeMillis();
        if (!full.equals(runText)) {
            runText = full;
            runWidth = paint.measureText(full);
            runSince = now;
        }
        float loop = runWidth + 64 * k, shift = Math.max(0, now - runSince - 1000) * 0.06f * k % loop;
        c.save();
        c.clipRect(x, base - paint.getTextSize() * 1.2f, x + width, base + paint.getTextSize() * 0.5f);
        c.drawText(full, x - shift, base, paint);
        c.drawText(full, x - shift + loop, base, paint);
        c.restore();
        return true;
    }

    private static final float CONTACT_BLUR = 10, LIFT_BLUR = 40;

    /**
     * Shadow "lift": a tight dark one where it meets the page and a wide soft one far below, which drops and darkens as
     * it rises (`f`). `strength` scales the darkness (lighter by day), `depth` the distances (a pill sits closer than a card).
     * Both blurs are fixed, so Shadows keeps one mask per corner radius for each.
     */
    private void liftShadow(Canvas c, RectF r, float radius, float f, float strength, float depth) {
        liftRect.set(r);
        liftRect.offset(0, (3 + 3 * f) * depth * k);
        shadow.setColor(Ui.alpha(0xFF000000, (0.42f - 0.08f * f) * strength));
        shadows.draw(c, liftRect, radius, CONTACT_BLUR * k, shadow);
        liftRect.set(r);
        liftRect.offset(0, (14 + 22 * f) * depth * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, (0.3f + 0.32f * f) * strength));
        shadows.draw(c, liftRect, radius, LIFT_BLUR * depth * k, shadowDeep);
    }

    /** The texts and places of the page (once, when it opens or the screen size changes: nothing is built per frame). */
    private void layoutInfo() {
        Recs.Pick p = infoPick;
        if (p == null || iTitle == null) return;
        float left = MARGIN * k, width = (I_COLUMN - MARGIN) * k;
        int wi = Math.max(1, Math.round(width));
        String title = p.title == null ? "" : p.title;
        infoTitle = StaticLayout.Builder.obtain(title, 0, title.length(), iTitle, wi)
                .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0, 0.96f).setIncludePad(false).build();
        List<String> parts = new ArrayList<>();
        if (p.year > 0) parts.add(String.valueOf(p.year));
        if (p.kind.equals("tv")) parts.add(Ui.tr("Series"));
        if (!languageName(p).isEmpty()) parts.add(languageName(p));   // the title's original language
        if (!p.genres.isEmpty()) parts.add(p.genres);
        if (!p.length.isEmpty()) parts.add(p.length);
        if (p.pkg == null) {   // not on the TV's apps (the Others tab, a search result): where it is, or when it comes
            long now = System.currentTimeMillis();
            if (p.inCinemas > now) parts.add(Ui.trf("In cinemas {date}", "date", shortDate(p.inCinemas)));
            if (p.streamingAt > now) parts.add(Ui.trf("Streaming {date}", "date", shortDate(p.streamingAt)));
            if (p.elsewhere != null) parts.add(Ui.trf("On {service}", "service", p.elsewhere));
            else if (p.rentOn != null) parts.add(Ui.trf("Rent on {service}", "service", p.rentOn));
        }
        boolean why = p.reason != null && !p.reason.isEmpty();
        if (why) parts.add(p.reason);   // why this pick ("Because you like Suriya"), last: dropped first when the line is full
        float metaW = width - (p.certification.isEmpty() ? 0 : iMeta.measureText(p.certification) + 50 * k);
        infoMeta = fitParts(parts, " · ", iMeta, metaW);   // whole parts: a genre is never cut
        infoMetaPlain = why && infoMeta.endsWith(p.reason) ? infoMeta.length() - p.reason.length() : infoMeta.length();   // the reason: in colour
        infoNote = "";   // an anime made from another series: which one, and what you saw of it
        Recs.Pick origin = infoRel == null ? null : infoRel.origin;
        if (origin != null && origin.title != null) {
            String name = origin.year > 0 ? origin.title + " (" + origin.year + ")" : origin.title;
            String note = infoRel.reedit ? Ui.trf("Re-edit of {title}", "title", name) : Ui.trf("From {title}", "title", name);
            int n = recs.watched().count(origin.id);
            if (Account.seen(getContext()).contains(Recs.key(origin))) note += " · " + Ui.tr("you watched it");
            else if (n > 0) note += " · " + Ui.plural("plural|one:you watched {n} episode of it|other:you watched {n} episodes of it", n);
            infoNote = cut(note, iMeta, width);
        }
        String[] directors = p.director.isEmpty() ? new String[0] : p.director.split(", ");
        infoDirLabel = (p.kind.equals("movie") ? Ui.tr("Director") : Ui.tr("Creator")).toUpperCase(Ui.locale());
        infoCastLabel = Ui.tr("Cast").toUpperCase(Ui.locale());
        infoCredCol = Math.max(iCredLabel.measureText(infoDirLabel), iCredLabel.measureText(infoCastLabel)) + 30 * k;
        infoPills[0] = p.score > 0 ? String.format(Ui.locale(), "%.1f", p.score) : "";
        infoPillNotes[0] = "";
        infoPills[1] = p.imdb > 0 ? String.format(Ui.locale(), "%.1f", p.imdb) : "";
        infoPillNotes[1] = p.imdbVotes > 0 ? p.votesText() : "";
        infoPills[2] = p.tomato > 0 ? p.tomato + "%" : "";
        infoPillNotes[2] = p.certifiedFresh ? Ui.tr("Certified Fresh") : "";
        String overview = p.overview.isEmpty() ? Ui.tr("No synopsis yet.") : p.overview;
        float moreW = iLabel.measureText(Ui.tr("More")) + 48 * k;
        infoOverview = foldWords(overview, iBody, wi, I_LINES, moreW);
        infoTruncated = !infoOverview.getText().toString().equals(overview);
        infoDirector = credits(directors, width - infoCredCol, 1);
        // The cast takes a second line only where it still ends above the action pills (drawInfo's steps, the same sums).
        boolean anyRating = false;
        for (String r : infoPills) anyRating |= !r.isEmpty();
        float y = 110 * k + infoTitle.getHeight() + 28 * k + (infoMeta.isEmpty() && p.certification.isEmpty() ? 0 : Ui.cap(iMeta) + 34 * k)
                + (infoNote.isEmpty() ? 0 : Ui.cap(iMeta) + 18 * k)
                + (anyRating ? 38 * k + 34 * k : 0) + infoOverview.getHeight() + 30 * k + (infoDirector == null ? 0 : infoDirector.getHeight() + 16 * k);
        int castLines = I_CHIPS_TOP * k - 44 * k - y >= 2 * iCredName.getFontSpacing() + 4 * k ? 2 : 1;
        String[] cast = p.cast.isEmpty() ? new String[0] : p.cast.split(", ");
        infoCast = credits(cast, width - infoCredCol, castLines);
        nameCount = 0;
        addNames(infoCast, cast, true, addNames(infoDirector, directors, false, 0));
        if (infoName >= nameCount) infoName = -1;
        infoOverviewFull = foldWords(overview, iBody, wi, I_LINES_MORE, iLabel.measureText(Ui.tr("Less")) + 48 * k);
        // The photo fills the screen; black from the left (the words) and from the bottom (the row) over it.
        infoScrimLeft = new LinearGradient(0, 0, w * 0.68f, 0, new int[] {0xFF000000, 0xF2000000, 0x00000000}, new float[] {0, 0.5f, 1}, Shader.TileMode.CLAMP);
        infoScrimBottom = new LinearGradient(0, h * 0.5f, 0, h, new int[] {0x00000000, 0xD9000000, 0xFF000000}, new float[] {0, 0.6f, 1}, Shader.TileMode.CLAMP);
        // Google TV's way: the actions as outlined pills, and under "Watch on" the services' tiles (Stremio's too).
        layoutInfoPills();
        for (String symbol : new String[] {"trailer", "play", "add", "bookmark", "hide", "check"}) {
            Symbols.warm(getContext(), symbol, 27 * k);
            Symbols.warm(getContext(), symbol, 27 * k * 1.1f);
        }
    }

    /** The pills' labels and where the row's pills sit: a label that grows ("Watched · 8/10") pushes the next one along. */
    private void layoutInfoPills() {
        float x = MARGIN * k, gap = 14 * k;
        for (int i = 0; i < infoActions.size(); i++) infoLabels[i] = infoLabel(i);
        for (int i = 0; i < infoActions.size(); i++) {
            if (infoRow(i) != 0) continue;
            float wi1 = infoRound(i) ? I_CHIP_H * k : 22 * k + 28 * k + 10 * k + iChip.measureText(infoLabels[i] == null ? "" : infoLabels[i]) + 24 * k;
            infoRects[i].set(x, I_CHIPS_TOP * k, x + wi1, (I_CHIPS_TOP + I_CHIP_H) * k);
            x += wi1 + gap;
        }
        // The tiles too: Stremio can join them after the page opened (StremioStreams answers late).
        float tx = MARGIN * k, tilesTop = (I_CHIPS_TOP + I_CHIP_H + 100) * k;
        for (int i = 0; i < infoActions.size(); i++) {
            if (infoRow(i) != 1) continue;
            infoRects[i].set(tx, tilesTop, tx + I_TILE_W * k, tilesTop + I_TILE_H * k);
            tx += (I_TILE_W + 22) * k;
        }
    }

    private static final float I_CHIPS_TOP = 690, I_CHIP_H = 54, I_TILE_W = 210, I_TILE_H = 118;

    /** Your verdicts and Download are round buttons, a symbol each: the name shows under the one in focus (three long pills ran off the row). */
    private boolean infoRound(int i) {
        String a = infoActions.get(i);
        return a.equals(Feedback.WATCHED) || a.equals(FAVORITE) || a.equals(Feedback.UP) || a.equals(Feedback.DOWN) || a.equals(DOWNLOAD);
    }

    /** 1: a place to watch it (a service's tile, Jellyfin, Stremio); 0: an action pill (download, trailer, watchlist, watched, not interested). */
    private int infoRow(int i) {
        return infoItems.get(i) != null || STREAM.equals(infoActions.get(i)) ? 1 : 0;
    }

    private int firstOfRow(int row) {
        for (int i = 0; i < infoActions.size(); i++) if (infoRow(i) == row) return i;
        return 0;
    }

    private boolean infoHasRow(int row) {
        for (int i = 0; i < infoActions.size(); i++) if (infoRow(i) == row) return true;
        return false;
    }

    /** The entry of `row` nearest to the focused one (horizontally), or -1. */
    private int infoNearest(int row) {
        int best = -1;
        float cx = infoRects[infoIndex].centerX();
        for (int i = 0; i < infoActions.size(); i++) {
            if (infoRow(i) != row) continue;
            if (best < 0 || Math.abs(infoRects[i].centerX() - cx) < Math.abs(infoRects[best].centerX() - cx)) best = i;
        }
        return best;
    }

    /** At most `lines` lines, cut after a whole word, with room for `reserve` after the last one (for "More"). */
    private static StaticLayout foldWords(String text, TextPaint paint, int width, int lines, float reserve) {
        StaticLayout all = wrapped(text, paint, width);
        if (all.getLineCount() <= lines) return all;
        String cut = text.substring(0, all.getLineEnd(lines - 1)).trim();
        while (true) {
            StaticLayout l = wrapped(cut.replaceAll("[\\s,;:.\u2013\u2014-]+$", "") + "\u2026", paint, width);
            int last = l.getLineCount() - 1;
            int space = cut.lastIndexOf(' ');
            if ((l.getLineCount() <= lines && l.getLineWidth(last) + reserve <= width) || cut.length() <= 1) return l;
            cut = space > 0 ? cut.substring(0, space).trim() : cut.substring(0, cut.length() - 1);   // no spaces (Japanese): a character
        }
    }

    private static StaticLayout wrapped(String text, TextPaint paint, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width).setLineSpacing(0, 1.18f).setIncludePad(false).build();
    }

    /** The parts joined while they fit (whole ones only). */
    private static String fitParts(List<String> parts, String sep, Paint paint, float width) {
        String out = "";
        for (String part : parts) {
            String next = out.isEmpty() ? part : out + sep + part;
            if (paint.measureText(next) > width) break;
            out = next;
        }
        return out;
    }

    /**
     * The names, whole, on up to `lines` lines of `width`, " · " between them (dim); what doesn't fit ends the last line
     * as "and 2 more". Null: none.
     */
    private StaticLayout credits(String[] names, float width, int lines) {
        if (names.length == 0) return null;
        StringBuilder text = new StringBuilder();
        int used = 0;
        for (int line = 0; line < lines && used < names.length; line++) {
            boolean last = line == lines - 1;
            int from = used;
            String row = "";
            while (used < names.length) {   // as many as fit the line (always one, however long: then it's cut)
                String next = used == from ? names[used] : row + " · " + names[used];
                if (used > from && iCredName.measureText(next) > width) break;
                row = next;
                used++;
            }
            while (last && used < names.length) {   // the last line also holds "and N more": names make room for it
                String more = Ui.trf("{names} and {n} more", "names", row, "n", names.length - used);
                if (iCredName.measureText(more) <= width || used - from <= 1) { row = more; break; }
                used--;
                row = String.join(" · ", java.util.Arrays.copyOfRange(names, from, used));
            }
            if (line > 0) text.append('\n');
            text.append(row);
        }
        String line = text.toString();
        android.text.SpannableString s = new android.text.SpannableString(line);
        for (int i = line.indexOf(" · "); i >= 0; i = line.indexOf(" · ", i + 3))
            s.setSpan(new android.text.style.ForegroundColorSpan(0x59FFFFFF), i + 1, i + 2, 0);
        int wi = Math.max(1, Math.round(width));
        return StaticLayout.Builder.obtain(s, 0, s.length(), iCredName, wi)
                .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(4 * k, 1).setIncludePad(false).build();
    }

    /** The photo couldn't be read: the card's picture stands in for good (the page stayed black). */
    private void photoFailed(Recs.Pick p) {
        if (infoPick != p) return;
        infoPhotoComing = false;
        invalidateOverlays();
    }

    /** The title's own photo at the screen's size, off the UI thread; until it comes, the card's picture stands in. */
    private void loadInfoPhoto(Recs.Pick p) {
        infoPhoto = null;
        java.io.File f = recs.readyImage(p);
        infoPhotoComing = f != null;
        infoPhotoWaitSince = f == null && p.backdrop != null ? SystemClock.uptimeMillis() : 0;
        if (f == null) return;
        int sw = Backdrop.W, sh = Backdrop.H;
        LOADER.execute(() -> {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getPath(), o);
                o.inJustDecodeBounds = false;
                o.inSampleSize = 1;
                while (o.outWidth / (o.inSampleSize * 2) >= sw) o.inSampleSize *= 2;
                Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
                if (b == null) {
                    handler.post(() -> photoFailed(p));
                    return;
                }
                float s = Math.max((float) sw / b.getWidth(), (float) sh / b.getHeight());
                Bitmap scaled = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true);
                // The faces come out from behind the words: the photo moves right until they sit in the clear part
                // (72% across), by 30% of the screen at most. What it uncovers on the left is under the black scrim.
                float[] face = Backdrop.subject(scaled);
                int shift = face == null ? 0 : Math.round(sw * Math.max(0, Math.min(0.30f, 0.72f - face[0])));
                Bitmap cropped;
                if (shift == 0) {
                    cropped = Bitmap.createBitmap(scaled, (scaled.getWidth() - sw) / 2, 0, sw, sh);   // the top: faces sit high
                } else {
                    cropped = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
                    new Canvas(cropped).drawBitmap(scaled, shift - (scaled.getWidth() - sw) / 2f, 0, null);
                }
                Bitmap gpu = cropped.copy(Bitmap.Config.HARDWARE, false);   // GPU memory only, as the backdrops
                Bitmap ready = gpu != null ? gpu : cropped;
                handler.post(() -> {
                    if (!(infoOpen && infoPick == p)) {
                        ready.recycle();   // the page closed or moved on meanwhile
                    } else {
                        infoPhoto = ready;
                        infoPhotoAt = SystemClock.uptimeMillis();
                        wake();
                        invalidateOverlays();
                    }
                });
            } catch (RuntimeException | OutOfMemoryError e) {
                AppLog.w("info photo: " + e);
                handler.post(() -> photoFailed(p));
            }
        });
    }

    private static String shortDate(long at) {
        return java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, Ui.locale()).format(new java.util.Date(at));
    }

    /** The row's names: short, one word or two, so the buttons keep an even spacing. */
    private String infoLabel(int i) {
        String a = infoActions.get(i);
        if (infoItems.get(i) != null) return Ui.trf("Watch on {service}", "service", infoItems.get(i).label);
        if (a.equals(DOWNLOAD) && infoQ != null) {   // on its way: how far, and how long still
            return infoQ.state == Downloads.DOWNLOADING && infoQ.secondsLeft >= 0 ? infoQ.percent() + "% · " + leftText(infoQ.secondsLeft) : stateText(infoQ);
        }
        boolean up = Feedback.UP.equals(infoPick.verdict);
        int rated = a.equals(Feedback.WATCHED) ? Account.watchedRating(getContext(), Recs.key(infoPick)) : 0;
        switch (a) {
            case Feedback.UP: return up ? Ui.tr("On watchlist") : Ui.tr("Watchlist");
            case REMIND: return up ? Ui.tr("Reminder set") : Ui.tr("Remind me");
            case Feedback.DOWN: return Ui.tr("Not interested");
            case FAVORITE: return Account.favorite(getContext(), Recs.key(infoPick)) ? Ui.tr("In Favorites") : Ui.tr("Add to Favorites");
            case Feedback.WATCHED: return rated > 0 ? Ui.trf("Watched · {n}/10", "n", rated)
                    : Account.watched(getContext(), Recs.key(infoPick)) ? Ui.tr("Watched") : Ui.tr("Mark as watched");
            case EPISODE: return epPill;
            case EPISODES: return Ui.tr("Episodes");
            default: return menuLabel(a);
        }
    }

    private boolean infoKey(KeyEvent e, boolean down) {
        if (epOpen) return episodeKey(e, down);
        if (epIn) return epKey(e, down);
        if (relRow >= 0) return relKey(e, down);
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && infoName >= 0) {   // along the names of its own list (the director's, or the cast)
                    int lo = infoName, hi = infoName, to = infoName + (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    while (lo > 0 && nameCast[lo - 1] == nameCast[infoName]) lo--;
                    while (hi < nameCount - 1 && nameCast[hi + 1] == nameCast[infoName]) hi++;
                    // A new press past an end goes round to the other end; a held key stops there.
                    if (e.getRepeatCount() == 0) to = to > hi ? lo : to < lo ? hi : to;
                    if (to >= lo && to <= hi && to != infoName) focusName(to);
                } else if (down && !infoOnMore) {
                    int next = infoIndex, dx = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    for (int step = 1; step < infoActions.size(); step++) {   // along its own row, wrapping
                        int j = wrap(infoIndex, dx * step, infoActions.size());
                        if (infoRow(j) == infoRow(infoIndex)) { next = j; break; }
                    }
                    if (next != infoIndex) {
                        infoIndex = next;
                        aim(infoFocus, infoIndex, false);
                        click.move();
                        announceForAccessibility(infoLabel(infoIndex));
                        wake();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0 && !okDown) menuOkDown = true;
                } else {
                    if (okDown) okDown = okHeld = false;
                    else if (menuOkDown && !e.isCanceled()) infoAct();
                    menuOkDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) {
                    if (infoBack.isEmpty()) closeInfo(); else infoGoBack();   // a page opened from the rows: the one before
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:   // up: the synopsis's "More" (when it was cut); down: back to the row
                if (down && e.getRepeatCount() == 0) {
                    boolean up = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP;
                    int row = infoRow(infoIndex), other = infoNearest(up ? 0 : 1);
                    if (infoName >= 0) {   // on a name. Up: the cast's first, the director's first, "More", then round to the first pill; down: the line below, then the pills
                        int cast = firstCast(), to = nameOn(nameLine[infoName] + 1, infoName);
                        if (up) to = !nameCast[infoName] ? -1 : nameLine[infoName] > nameLine[cast] ? cast : cast > 0 ? 0 : -1;   // the cast's second line: its first line before the director
                        if (to >= 0) {
                            focusName(to);
                        } else if (up && infoTruncated) {
                            focusName(-1);
                            infoOnMore = true;
                            infoMore.target = 1;
                            announceForAccessibility(Ui.tr("More"));
                        } else {
                            focusName(-1);
                            if (up) infoIndex = firstOfRow(0);
                            aim(infoFocus, infoIndex, false);
                            announceForAccessibility(infoLabel(infoIndex));
                        }
                        return true;
                    }
                    if (up && infoOnMore) {   // the top of the page: round to the first pill
                        infoOnMore = false;
                        infoMore.target = 0;
                        infoIndex = firstOfRow(0);
                        aim(infoFocus, infoIndex, false);
                        click.move();
                        announceForAccessibility(infoLabel(infoIndex));
                        wake();
                        return true;
                    }
                    if (nameCount > 0 && !infoExpanded && (up ? row == 0 || !infoHasRow(0) : infoOnMore)) {
                        focusName(up ? firstCast() : 0);   // up from the pills: the cast's first name; down from "More": the first of all
                        return true;
                    }
                    if (!up && !infoOnMore && relAny() && (row == 1 || !infoHasRow(1))) {   // the last row: on to the collection and more like it
                        enterRel(relPicks[0].isEmpty() ? 1 : 0);
                        return true;
                    }
                    if (!infoOnMore && ((up && row == 1) || (!up && row == 0)) && other >= 0) {   // between the pills and the tiles
                        infoIndex = other;
                        aim(infoFocus, infoIndex, false);
                        click.move();
                        announceForAccessibility(infoLabel(infoIndex));
                        wake();
                    } else if (up != infoOnMore && (!up || infoTruncated) && (!up || row == 0 || !infoHasRow(0))) {
                        infoOnMore = up;
                        infoMore.target = up ? 1 : 0;
                        aim(infoFocus, up ? -1 : infoIndex, false);
                        click.move();
                        announceForAccessibility(up ? (infoExpanded ? Ui.tr("Less") : Ui.tr("More")) : infoLabel(infoIndex));
                        wake();
                    }
                }
                return true;
            default:
                return false;
        }
    }

    private void infoAct() {
        if (infoName >= 0) {
            searchPerson(nameText[infoName]);
            return;
        }
        if (infoOnMore) {   // the synopsis in full, or folded again
            infoExpanded = !infoExpanded;
            click.open();
            announceForAccessibility(infoExpanded ? infoPick.overview : Ui.tr("Less"));
            invalidateOverlays();
            return;
        }
        if (infoIndex >= infoActions.size()) return;
        String a = infoActions.get(infoIndex);
        Recs.Pick p = infoPick;
        RectF r = infoRects[infoIndex];
        click.open();
        if (a.equals(TRAILER)) {
            playTrailer(p, r);
        } else if (a.equals(STREAM)) {
            openStream(p, r);
        } else if (a.equals(DOWNLOAD)) {
            if (infoQ != null) openQueue(p.id);   // already on its way: the panel, on its row
            else openDownload();
        } else if (a.equals(JELLYFIN)) {
            openJellyfin(p, r);
        } else if (a.equals(EPISODE)) {   // the list, on your next episode with its panel open (one to come, or all watched: the list alone)
            if (epAny()) {
                epIndex = epNext >= 0 ? epNext : eps.size() - 1;
                enterEp();
                if (epNext >= 0 && eps.get(epNext).out()) openEpisode();
            }
        } else if (a.equals(EPISODES)) {
            if (epOn && !epSeasons.isEmpty()) enterEp();
        } else if (a.equals(Feedback.WATCHED)) {
            openRatingMenu(p, r);
        } else if (a.equals(FAVORITE)) {
            String key = Recs.key(p);
            if (Account.favorite(getContext(), key)) {
                favorite(p, false);
            } else if (Account.watchedRating(getContext(), key) > 0) {
                favorite(p, true);
            } else {   // not rated yet: a favorite is one you watched, so its rating first
                openRatingMenu(p, r);
                heartAfterRating = p;
                showToast(Ui.tr("Rate it to add it to Favorites"), NOTE_INFO);
            }
        } else if (a.equals(Feedback.UP) || a.equals(Feedback.DOWN) || a.equals(REMIND)) {
            verdict(p, a.equals(REMIND) ? Feedback.UP : a);
            layoutInfoPills();   // "· given" follows
            invalidateOverlays();
        } else {   // one of its services: that app, on the title's page when there is a link
            Watching.launched(getContext(), p, p.pkgOf(a), p.linkOf(a));
            HomeApps.Item it = HomeApps.app(p.pkgOf(a), Recs.SERVICE_NAME.get(a), p.linkOf(a));
            boolean opened = HomeApps.open(activity, it, this, Math.round(r.left), Math.round(r.top), Math.round(r.width()), Math.round(r.height()));
            if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", it.label), NOTE_ERROR);
        }
    }

    private static final int[] RATING_ORDER = {1, 0, 2};   // IMDb, TMDB, Rotten Tomatoes, as on the cards
    private static final String[] LOGO_WORDS = {"TMDB", "IMDb", ""};

    /** The width of rating `i`'s logo: TMDB's and IMDb's word boxes, Rotten Tomatoes' tomato. */
    private float logoWidth(int i) {
        return i == 2 ? 26 * k : iLogo.measureText(LOGO_WORDS[i]) + 12 * k;
    }

    /** Rating `i` as a glass pill at `left`: its logo, the number, a dim note; returns where the next one starts. */
    private float ratingAt(Canvas c, int i, float left, float top, float h, float pad) {
        String text = infoPills[i], note = infoPillNotes[i];
        if (text == null || text.isEmpty()) return left;
        float lw = logoWidth(i), gap = 10 * k;
        float w = pad + lw + gap + iPill.measureText(text) + (note.isEmpty() ? 0 : gap + iPillNote.measureText(note)) + pad;
        tmp.set(left, top, left + w, top + h);
        fill.setShader(null);
        fill.setColor(0x1FFFFFFF);
        c.drawRoundRect(tmp, h / 2, h / 2, fill);
        float cy = tmp.centerY(), x = left + pad;
        drawLogo(c, i, x, cy, 1, 1);
        x += lw + gap;
        c.drawText(text, x, cy + Ui.halfCap(iPill), iPill);
        if (!note.isEmpty()) c.drawText(note, x + iPill.measureText(text) + gap, cy + Ui.halfCap(iPillNote), iPillNote);
        return left + w + 14 * k;
    }

    /** Rating `i`'s logo (0 TMDB, 1 IMDb, 2 Rotten Tomatoes) from `x`, centered on `cy`, at `scale`, `a` opaque. */
    private void drawLogo(Canvas c, int i, float x, float cy, float scale, float a) {
        c.save();
        c.translate(x, cy);
        c.scale(scale, scale);
        fill.setShader(null);
        if (i == 2) {   // the tomato: red, a green leaf on top
            fill.setColor(Ui.alpha(0xFFFA320A, a));
            c.drawCircle(13 * k, 2 * k, 11 * k, fill);
            fill.setColor(Ui.alpha(0xFF00912D, a));
            c.drawOval(8 * k, -13 * k, 18 * k, -7 * k, fill);
        } else {   // the word in its box: TMDB green to blue, IMDb yellow
            float bh = 24 * k;
            tmp.set(0, -bh / 2, logoWidth(i), bh / 2);
            fill.setColor(i == 0 ? Ui.alpha(0xFFFFFFFF, a) : Ui.alpha(0xFFF5C518, a));   // a shader draws at the paint's alpha
            if (i == 0) fill.setShader(tmdbLogo);
            c.drawRoundRect(tmp, (i == 0 ? 5 : 4) * k, (i == 0 ? 5 : 4) * k, fill);
            fill.setShader(null);
            iLogo.setColor(Ui.alpha(i == 0 ? 0xFF0D253F : 0xFF000000, a));
            c.drawText(LOGO_WORDS[i], 6 * k, Ui.halfCap(iLogo), iLogo);
        }
        c.restore();
    }

    private void drawCredit(Canvas c, String label, StaticLayout names, float left, float top, boolean cast) {
        c.drawText(label, left, top + names.getLineBaseline(0), iCredLabel);
        c.save();
        c.translate(left + infoCredCol, top);
        names.draw(c);
        for (int i = 0; i < nameCount; i++) {   // the focused name: a white pill, the name dark on it (as "More")
            float f = Ui.clamp(nameFocus[i].value);
            if (nameCast[i] != cast || f < 0.01f) continue;
            // the pill ends just past the dot after the name: the dot is covered whole, not cut in half
            float base = names.getLineBaseline(nameRow[i]), pad = iCredName.measureText(" · ") - iCredName.measureText(" ") + 3 * k;
            tmp.set(nameX1[i] - pad, base - Ui.cap(iCredName) - 11 * k, nameX2[i] + pad, base + 11 * k);
            fill.setShader(null);
            fill.setColor(Ui.alpha(0xFFFFFFFF, f));
            c.drawRoundRect(tmp, tmp.height() / 2, tmp.height() / 2, fill);
            int was = iCredName.getColor();
            iCredName.setColor(blend(0xFFFFFFFF, L_INK, f));
            c.drawText(nameText[i], nameX1[i], base, iCredName);
            iCredName.setColor(was);
        }
        c.restore();
    }

    /** The names of `layout` shown whole, with where each sits; returns the page line after its last. */
    private int addNames(StaticLayout layout, String[] names, boolean cast, int firstLine) {
        if (layout == null) return firstLine;
        String text = layout.getText().toString();
        int from = 0;
        for (String name : names) {
            int at = name.isEmpty() ? -1 : text.indexOf(name, from);
            if (at < 0 || nameCount == NAMES_MAX) break;   // the rest is in "and N more"
            from = at + name.length();
            int line = layout.getLineForOffset(at);
            if (layout.getEllipsisCount(line) > 0 && from > layout.getLineStart(line) + layout.getEllipsisStart(line)) break;   // cut short
            nameText[nameCount] = name;
            nameX1[nameCount] = layout.getPrimaryHorizontal(at);
            nameX2[nameCount] = nameX1[nameCount] + iCredName.measureText(name);
            nameRow[nameCount] = line;
            nameLine[nameCount] = firstLine + line;
            nameCast[nameCount++] = cast;
        }
        return firstLine + layout.getLineCount();
    }

    /** The focus onto name `i` (from the pills or "More"), or off the names with -1. */
    private void focusName(int i) {
        infoName = i;
        aim(nameFocus, i, false);
        if (i >= 0) {
            infoOnMore = false;
            infoMore.target = 0;
            aim(infoFocus, -1, false);
            announceForAccessibility(nameText[i]);
        }
        click.move();
        wake();
    }

    /** The cast's first name (the director's come before it), or 0 without a cast. */
    private int firstCast() {
        for (int i = 0; i < nameCount; i++) if (nameCast[i]) return i;
        return 0;
    }

    /** The name on page line `line` nearest (horizontally) to name `from`, or -1 when that line has none. */
    private int nameOn(int line, int from) {
        int best = -1;
        float cx = from < 0 ? 0 : (nameX1[from] + nameX2[from]) / 2;
        for (int i = 0; i < nameCount; i++) {
            if (nameLine[i] != line) continue;
            if (best < 0 || Math.abs((nameX1[i] + nameX2[i]) / 2 - cx) < Math.abs((nameX1[best] + nameX2[best]) / 2 - cx)) best = i;
        }
        return best;
    }

    /** OK on a name: Search with the name typed (it finds people by name; its Movies/Series and language filters apply). */
    private void searchPerson(String name) {
        NameBack from = new NameBack(infoPick, infoInRow, new ArrayList<>(infoBack), infoName, searchOpen ? field.getText().toString() : null);
        click.open();
        closeInfo();
        if (!searchOpen) openSearch(false);
        nameBack.add(from);   // Back in Search comes back to this page
        if (nameBack.size() > INFO_BACK_MAX) nameBack.remove(0);
        recs.rememberSearch(name);
        searchFor(name);
        layoutSearchPills();
    }

    /**
     * The Info page's photo, its fades to black and the title at the top once slid up to the rows: a layer of its own
     * under the page's words and cards, redrawn only when the photo or the slide changes. Drawn with them, every move
     * along the pills or the rows redrew four full-screen passes (86-100 ms a frame on a TCL Google TV).
     */
    private void drawInfoBg(Canvas c) {
        Recs.Pick p = infoPick;
        if (p == null || infoTitle == null) return;
        c.drawColor(0xFF000000);   // opaque: nothing of the home screen shows through
        // The photo, full screen: its own (sharp) once decoded, the card's picture until then.
        if (infoPhoto != null) {
            imagePaint.setAlpha(Math.round(255 * Ui.clamp((SystemClock.uptimeMillis() - infoPhotoAt) / (float) PHOTO_FADE_MS)));
            c.drawBitmap(infoPhoto, null, screen, imagePaint);
            imagePaint.setAlpha(255);
        } else if (!infoPhotoComing && infoPhotoWaitSince != 0 && SystemClock.uptimeMillis() - infoPhotoWaitSince < 20_000) {
            boolean loading = cardsLoading;   // the skeleton sets it for the card rows' shimmer
            drawSkeleton(c, screen, 0, true);
            cardsLoading = loading;
        } else if (!infoPhotoComing) {   // no photo on disk and none coming (a failed download): the card's picture
            Backdrop b = recs.backdrop(p);
            Recs.Thumb t = b == null || b.wide == null ? recs.thumb(p) : null;
            if (b != null && b.wide != null) roundImageCover(c, b.wide, b.wideShader, screen, 0);
            else if (t != null) roundImageCover(c, t.bitmap, t.shader, screen, 0);
        }
        fill.setColor(0xFF000000);
        fill.setShader(infoScrimLeft);
        c.drawRect(screen, fill);
        fill.setShader(infoScrimBottom);
        c.drawRect(screen, fill);
        fill.setShader(null);
        float sc = infoBgSlide;
        if (sc > 0.001f) {   // slid up to the rows: the photo darker, the title small at the top
            fill.setColor(Ui.alpha(0xFF000000, 0.55f * sc));
            c.drawRect(screen, fill);
            rCrumb.setAlpha(Math.round(235 * sc));
            c.drawText(relCrumb, MARGIN * k, 150 * k, rCrumb);
        }
    }

    /** The page's words, pills, tiles and rows, over drawInfoBg's layer (both fade with the page: the layers' alpha). */
    private void drawInfo(Canvas c) {
        Recs.Pick p = infoPick;
        if (p == null || infoTitle == null) return;
        int save = c.save();
        float sc = Ui.clamp(infoScroll.value);
        float slid = Math.max(0, infoScroll.value) * I_SCROLL * k;
        c.translate(0, -slid);
        // The words go up under the small title at the top (a clip: fading them took an offscreen copy of the page per frame)
        if (sc > 0.001f) c.clipRect(0, slid + 190 * k * Ui.clamp(sc * 5), w, slid + h);
        if (sc < 0.999f) {
            drawInfoTop(c, p);
            drawRelHint(c);
        }
        drawRelRows(c);
        c.restoreToCount(save);
    }

    /** The page above its rows: title, meta line, ratings, synopsis, credits, the action pills and "Watch on". */
    private void drawInfoTop(Canvas c, Recs.Pick p) {
        // The words, in the left column.
        float left = MARGIN * k, y = 110 * k;
        c.save();
        c.translate(left, y);
        infoTitle.draw(c);
        c.restore();
        y += infoTitle.getHeight() + 28 * k;
        if (!infoMeta.isEmpty() || !p.certification.isEmpty()) {
            c.drawText(infoMeta, 0, infoMetaPlain, left, y + Ui.cap(iMeta), iMeta);
            if (infoMetaPlain < infoMeta.length()) {
                int was = iMeta.getColor();
                iMeta.setColor(WHY_COLOR);
                c.drawText(infoMeta, infoMetaPlain, infoMeta.length(), left + iMeta.measureText(infoMeta, 0, infoMetaPlain), y + Ui.cap(iMeta), iMeta);
                iMeta.setColor(was);
            }
            if (!p.certification.isEmpty()) {   // the age rating in a thin box, after the line
                float cx = left + (infoMeta.isEmpty() ? 0 : iMeta.measureText(infoMeta) + 22 * k), ch = Ui.cap(iMeta) + 14 * k, cw = iMeta.measureText(p.certification) + 20 * k;
                tmp.set(cx, y - 7 * k, cx + cw, y - 7 * k + ch);
                border.setColor(0x80FFFFFF);
                c.drawRoundRect(tmp, 6 * k, 6 * k, border);
                c.drawText(p.certification, cx + 10 * k, y + Ui.cap(iMeta), iMeta);
            }
            y += Ui.cap(iMeta) + (infoNote.isEmpty() ? 34 : 18) * k;
        }
        if (!infoNote.isEmpty()) {   // "Re-edit of Dragon Ball Super (2015)", a line of its own in the reason's colour
            int was = iMeta.getColor();
            iMeta.setColor(WHY_COLOR);
            c.drawText(infoNote, left, y + Ui.cap(iMeta), iMeta);
            iMeta.setColor(was);
            y += Ui.cap(iMeta) + 34 * k;
        }
        float x = left, ph = 38 * k;
        for (int i : RATING_ORDER) x = ratingAt(c, i, x, y, ph, 16 * k);
        if (x > left) y += ph + 34 * k;
        StaticLayout body = infoExpanded ? infoOverviewFull : infoOverview;
        c.save();
        c.translate(left, y);
        body.draw(c);
        c.restore();
        if (infoTruncated) {   // "More" (or "Less") after the last line; focused: a white pill, dark text
            int last = body.getLineCount() - 1;
            String more = (infoExpanded ? Ui.tr("Less") : Ui.tr("More"));
            float f = Ui.clamp(infoMore.value), mw = iLabel.measureText(more), pad = 16 * k;
            float mx = left + body.getLineWidth(last) + 18 * k, base = y + body.getLineBaseline(last);
            tmp.set(mx, base - Ui.cap(iLabel) - 12 * k, mx + mw + 2 * pad, base + 12 * k);
            fill.setColor(Ui.alpha(0xFFFFFFFF, 0.16f + 0.84f * f));
            c.drawRoundRect(tmp, tmp.height() / 2, tmp.height() / 2, fill);
            int was = iLabel.getColor();
            iLabel.setColor(blend(0xFFFFFFFF, 0xFF000000, f));
            iLabel.setTextAlign(Paint.Align.LEFT);
            c.drawText(more, mx + pad, base, iLabel);
            iLabel.setTextAlign(Paint.Align.CENTER);
            iLabel.setColor(was);
        }
        y += body.getHeight() + 30 * k;
        if (!infoExpanded) {   // in full, the synopsis takes the credits' room
            // Label small and dim, the names bright: what the eye looks for (the same baseline for both)
            if (infoDirector != null) {
                drawCredit(c, infoDirLabel, infoDirector, left, y, false);
                y += infoDirector.getHeight() + 16 * k;
            }
            if (infoCast != null) drawCredit(c, infoCastLabel, infoCast, left, y, true);
        }
        // The action pills: smoked glass as the Search page's, white when focused; the verdict given lit in green.
        for (int i = 0; i < infoActions.size(); i++) {
            if (infoRow(i) != 0) continue;
            String a = infoActions.get(i);
            RectF rr = infoRects[i];
            float f = Ui.clamp(infoFocus[i].value), rad = rr.height() / 2;
            boolean heart = a.equals(FAVORITE);
            boolean given = a.equals(p.verdict) || (a.equals(Feedback.WATCHED) && Account.watched(getContext(), Recs.key(p))) || (heart && Account.favorite(getContext(), Recs.key(p)));
            int givenInk = heart ? HEART : GIVEN;
            liftShadow(c, rr, rad, f, 0.8f, 0.5f);
            scene.glass(c, rr, rad, SMOKE, 0.55f, 0, 0, 0.02f, 1 - f);
            fill.setShader(null);
            if (given && !infoRound(i) && f < 0.99f) {   // a pill already given ("Reminder set") is tinted green; a round button's coloured symbol says it alone
                fill.setColor(Ui.alpha(givenInk, 0.2f * (1 - f)));
                c.drawRoundRect(rr, rad, rad, fill);
            }
            if (f > 0.01f) {
                fill.setColor(Ui.alpha(0xFFFFFFFF, f));
                c.drawRoundRect(rr, rad, rad, fill);
            }
            boolean round = infoRound(i);
            float icx = round ? rr.centerX() : rr.left + 22 * k + 14 * k, icy = rr.centerY();
            if (a.equals(DOWNLOAD) && infoQ != null) {   // on its way: a ring round a small symbol, in the state's colour
                int state = infoQ.state, color = blend(Q_COLORS[state], 0xFF000000, 0.36f * f);
                float ring = 15 * k;
                rim.setShader(null);
                rim.setStrokeWidth(3.5f * k);
                rim.setColor(Ui.alpha(blend(0xFFFFFFFF, 0xFF000000, f), 0.25f));
                c.drawCircle(icx, icy, ring, rim);
                rim.setColor(color);
                tmp.set(icx - ring, icy - ring, icx + ring, icy + ring);
                c.drawArc(tmp, -90, state == Downloads.IMPORTING ? 360 : 3.6f * infoQ.percent(), false, rim);
                rim.setStrokeWidth(2.5f * k);
                Symbols.draw(getContext(), c, state == Downloads.PAUSED ? "pause" : state == Downloads.FAILED || state == Downloads.STALLED ? "warning" : "download",
                        icx, icy, 15 * k, color);
            } else if (!drawBrand(c, a, icx, icy, 20 * k)) {
                Symbols.draw(getContext(), c, menuSymbol(a, given), icx, icy, 20 * k, given ? givenInk : blend(0xFFFFFFFF, L_INK, f));
            }
            if (round) {   // its name: under it, while it has the focus
                if (f > 0.01f && infoLabels[i] != null) {
                    iChip.setColor(Ui.alpha(0xFFFFFFFF, f));
                    c.drawText(infoLabels[i], Math.max(left, rr.centerX() - iChip.measureText(infoLabels[i]) / 2), rr.bottom + 34 * k, iChip);
                }
                continue;
            }
            iChip.setColor(blend(0xFFFFFFFF, L_INK, f));
            c.drawText(infoLabels[i], icx + 14 * k + 10 * k, icy + Ui.halfCap(iChip), iChip);
        }
        iChip.setColor(0xFFFFFFFF);
        // Where to watch it: the services' tiles and Stremio's, under their heading.
        if (infoHasRow(1)) {
            float top = infoRects[firstOfRow(1)].top;
            c.drawText(Ui.tr("Watch on"), left, top - 22 * k, iMeta);
            for (int i = 0; i < infoActions.size(); i++) {
                if (infoRow(i) != 1) continue;
                RectF rr = infoRects[i];
                float f = Ui.clamp(infoFocus[i].value);
                HomeApps.Item it = infoItems.get(i);
                if (it != null) {
                    drawCard(c, it, rr, 16 * k, f, 0.1f);
                } else {   // Stremio: its purple, its diamond and its name
                    float s = 1 + 0.1f * f, cx = rr.centerX(), cy = rr.centerY(), rad = 16 * k * s;
                    cell.set(cx - rr.width() * s / 2, cy - rr.height() * s / 2, cx + rr.width() * s / 2, cy + rr.height() * s / 2);
                    liftShadow(c, cell, rad, f, 1, 0.8f);
                    fill.setShader(null);
                    fill.setColor(0xFF241A52);
                    c.drawRoundRect(cell, rad, rad, fill);
                    if (f > 0.01f) {
                        rim.setShader(null);
                        rim.setColor(Ui.alpha(0xFFFFFFFF, f));
                        c.drawRoundRect(cell, rad, rad, rim);
                    }
                    String name = "Stremio";   // a name, not translated
                    float tw = iTile.measureText(name), mark = 30 * k, total = mark + 12 * k + tw;
                    c.save();   // the mark and the name grow as one with the tile (sized apart, the name slid sideways)
                    c.scale(s, s, cx, cy);
                    drawBrand(c, STREAM, cx - total / 2 + mark / 2, cy, mark);
                    c.drawText(name, cx - total / 2 + mark + 12 * k, cy + Ui.halfCap(iTile), iTile);
                    c.restore();
                    if (infoStreamPending) {   // still asking its add-ons: dimmed, the cards' loading light over it
                        fill.setColor(0x8C000000);
                        c.drawRoundRect(cell, rad, rad, fill);
                        sweep(c, cell, rad, 0.09f);
                    }
                }
            }
        }
    }

    // MARK: - Download picker: a glass panel with what Radarr's indexers have, each release as readable chips; OK sends one

    private void openDownload() {   // the Info page's Download pill; its OK already clicked
        Recs.Pick p = infoPick;
        if (p != null) openDownload(p.id, p.title == null ? "" : p.title, p.year, null, p.lang);
    }

    /** `replace`: the download this choice takes the place of (the panel's "Pick another release"), or null. */
    private void openDownload(int tmdbId, String title, int year, Downloads.Item replace, String lang) {
        if (dlOpen) return;
        dlOriginal = lang == null || lang.isEmpty() ? "" : new Locale(lang).getDisplayLanguage(Locale.ENGLISH);   // "ja" → "Japanese", Radarr's names
        dlMovie = tmdbId;
        dlTitle = title;
        dlYear = year;
        dlReplace = replace;
        dlRes = recs.downloadFilter("res");   // as the last film's list was left
        dlSite = recs.downloadFilter("site");
        dlLang = recs.downloadFilter("lang");
        dlNoCam = !recs.downloadFilter("cam").isEmpty();
        dlSort = Math.max(0, "0123".indexOf(recs.downloadFilter("sort")));
        dlOnFilter = false;
        dlFilterIndex = 0;
        dlChips.clear();   // the last film's
        dlFilter.snap(0);
        dlOpen = true;
        dl.target = 1;
        startSearch();
        announceForAccessibility(Ui.tr("Download") + ". " + dlStatus);
    }

    /** Asks Radarr (again): when the picker opens, and from "Search again" / "Try again". */
    private void startSearch() {
        dlSession++;
        dlState = D_LOADING;
        dlAsked = dlSending = dlHasFile = dlOkDown = false;
        dlRows = new ArrayList<>();
        dlItems = new ArrayList<>();
        dlBest = null;
        dlIndex = 0;
        dlFocus.snap(0);
        dlScroll.snap(0);
        layoutDownload();
        final int session = dlSession;
        final String base = Keys.radarrUrl(), key = Keys.radarr(), title = dlTitle;
        final int id = dlMovie, year = dlYear;
        final Radarr.Cancel search = new Radarr.Cancel();
        dlSearch = search;
        DOWNLOADS.execute(() -> {
            Radarr.Result r;
            try {
                r = Radarr.search(base, key, id, title, year, () -> handler.post(() -> {
                    if (!dlOpen || session != dlSession || dlState != D_LOADING) return;
                    dlAsked = true;
                    layoutDownload();
                    announceForAccessibility(dlStatus);
                    toastLayer.invalidate();
                }), search);
            } catch (Throwable t) {   // nothing may leave this thread: three crashes send the TV back to its own home screen
                r = new Radarr.Result();
                r.state = Radarr.BAD_ANSWER;
            }
            final Radarr.Result done = r;
            handler.post(() -> {
                if (dlOpen && session == dlSession) {
                    dlSearch = null;
                    dlArrived(done);
                }
            });
        });
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    private void dlArrived(Radarr.Result r) {
        dlOkDown = false;
        if (r.state == Radarr.OK) {
            dlRows = r.rows;
            dlHasFile = r.hasFile;
            dlState = dlRows.isEmpty() ? D_EMPTY : D_LIST;
        } else {
            dlState = D_FAILED;
            dlFailState = r.state;
            dlFailMessage = r.message;
        }
        dlIndex = 0;
        dlFocus.snap(0);
        dlScroll.snap(0);
        layoutDownload();
        announceForAccessibility(dlState == D_LIST && !dlItems.isEmpty() ? dlStatus + ". " + dlRowText(0) : dlMessage + ". " + dlButton);
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    /** Back, Home or the Info page closing. `quiet`: the caller makes the sound. */
    private void closeDownload(boolean quiet) {
        dlOpen = false;
        if (menuOpen && menuPills == DL_LIST) closeMenu();
        dlSession++;   // an answer still on its way is dropped
        if (dlSearch != null) {
            dlSearch.cancel();
            dlSearch = null;
        }
        dl.target = 0;
        dlSending = dlOkDown = false;
        if (!quiet) {
            if (infoOpen) {
                int at = infoActions.indexOf(DOWNLOAD);
                if (at >= 0) infoIndex = at;
                aim(infoFocus, infoIndex, false);
            } else if (dlReplace != null) {   // it came from the Downloads panel: back to it
                openQueue(dlMovie);
            }
            if (running) click.move();
        }
        dlReplace = null;
        wake();
        invalidateOverlays();
        spoken.focusMoved();
    }

    private boolean dlKey(KeyEvent e, boolean down) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && dlState == D_LIST && !dlSending) {
                    boolean downward = code == KeyEvent.KEYCODE_DPAD_DOWN;
                    if (dlOnFilter) {
                        if (downward && !dlItems.isEmpty()) dlFocusFilter(false);
                    } else if (!downward && dlIndex == 0) {   // above the first release: the filter and the order
                        if (e.getRepeatCount() == 0) dlFocusFilter(true);
                    } else {
                        int to = Math.max(0, Math.min(dlItems.size() - 1, dlIndex + (downward ? 1 : -1)));
                        if (to != dlIndex) {
                            dlIndex = to;
                            dlFocus.target = to;
                            dlScrollTo();
                            click.move();
                            announceForAccessibility(dlRowText(to));
                            wake();
                        }
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && dlState == D_LIST && dlOnFilter && !dlSending) {
                    int n = dlChips.size(), to = (dlFilterIndex + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : n - 1)) % n;   // wraps: left of the first is the last
                    if (to != dlFilterIndex) {
                        dlFilterIndex = to;
                        click.move();
                        announceForAccessibility(dlFilterLabels[to]);
                        wake();
                        toastLayer.invalidate();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) dlOkDown = true;   // the OK that opened the picker came up before it: it never sends
                } else {
                    if (dlOkDown && !e.isCanceled()) {
                        if (dlState == D_EMPTY || dlState == D_FAILED) {   // "Search again" / "Try again"
                            click.open();
                            startSearch();
                        } else if (dlOnFilter) {
                            dlApplyFilter();
                        } else {
                            dlSend();
                        }
                    }
                    dlOkDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) closeDownload(false);
                return true;
            default:
                return false;
        }
    }

    private void dlFocusFilter(boolean on) {
        dlOnFilter = on;
        dlFilter.target = on ? 1 : 0;
        click.move();
        announceForAccessibility(on ? dlFilterLabels[dlFilterIndex] : dlRowText(dlIndex));
        wake();
        toastLayer.invalidate();
    }

    /** OK on a chip: a resolution or Hide CAM on or off, Clear, or the list of languages, sites or orders under it. The focus stays on the chips. */
    private void dlApplyFilter() {
        String a = dlChips.get(dlFilterIndex);
        if (a.equals(D_LANG) || a.equals(D_SITE) || a.equals(D_SORT)) {
            menuPick = null;
            menuPills = DL_LIST;
            menuActions.clear();
            if (a.equals(D_SORT)) {
                for (int i = 0; i < 4; i++) menuActions.add("dlo:" + i);
            } else {
                String kind = a.equals(D_LANG) ? "dll:" : "dls:";
                menuActions.add(kind);   // all of them
                for (String each : a.equals(D_LANG) ? dlLangAll : dlSiteAll) if (menuActions.size() < MENU_MAX) menuActions.add(kind + each);
            }
            openMenu(null, dlFilterRects[dlFilterIndex]);
            menuIndex = Math.max(0, menuActions.indexOf(chosen().split(",")[0]));
            aim(menuFocus, menuIndex, true);
            return;
        }
        if (a.equals(CLEAR_FILTERS)) {
            dlRes = dlSite = dlLang = "";
            dlNoCam = false;
            dlSort = Releases.BEST;
        } else if (a.equals(D_CAM)) {
            dlNoCam = !dlNoCam;
        } else {
            dlRes = Rows.toggled(dlRes, a.substring("res:".length()), dlResAll);
        }
        click.open();
        dlFiltered();
    }

    /** What the open list has checked, comma separated. */
    private String dlChosen() {
        String first = menuActions.get(0);
        if (first.startsWith("dlo:")) return "dlo:" + dlSort;
        String kind = first.substring(0, 4), on = kind.equals("dll:") ? dlLangOn : dlSiteOn;
        return kind + on.replace(",", "," + kind);
    }

    /** OK in a chip's list: a language or a site on or off (the list stays open for the next), or the order (it closes). */
    private void dlChoose(String a) {
        click.open();
        String one = a.substring(4);
        if (a.startsWith("dlo:")) {
            dlSort = Integer.parseInt(one);
            closeMenu();
        } else if (a.startsWith("dll:")) {
            dlLang = one.isEmpty() ? "" : Rows.toggled(dlLangOn, one, dlLangAll);
        } else {
            dlSite = one.isEmpty() ? "" : Rows.toggled(dlSiteOn, one, dlSiteAll);
        }
        dlFiltered();
        if (menuOpen) {
            layoutMenu();
            announceForAccessibility(pillLabel(a, chosen()));
        }
    }

    /** After a choice on the chips: it is kept for the next film, and the list starts again from its first release. */
    private void dlFiltered() {
        recs.setDownloadFilter("res", dlRes);
        recs.setDownloadFilter("site", dlSite);
        recs.setDownloadFilter("lang", dlLang);
        recs.setDownloadFilter("cam", dlNoCam ? "1" : "");
        recs.setDownloadFilter("sort", String.valueOf(dlSort));
        dlIndex = 0;
        dlFocus.snap(0);
        dlScroll.snap(0);
        layoutDownload();
        if (!menuOpen) announceForAccessibility(dlStatus);
        wake();
        invalidateOverlays();
    }

    /** The smallest scroll that keeps the focused row among the five whole ones. */
    private void dlScrollTo() {
        float first = dlScroll.target;
        if (dlIndex < first) first = dlIndex;
        else if (dlIndex > first + 4) first = dlIndex - 4;
        dlScroll.target = first;
    }

    /** OK on the focused release: Radarr hands it to its download client (it can take 10 to 30 s). */
    private void dlSend() {
        if (!dlOpen || dlState != D_LIST || dlSending || dlOnFilter || dlIndex >= dlItems.size()) return;
        final Releases.Row row = dlItems.get(dlIndex).row;
        final int session = dlSession;
        final String base = Keys.radarrUrl(), key = Keys.radarr(), qbit = Keys.qbittorrentUrl();
        final Downloads.Item replace = dlReplace;
        // Short enough for a notice: the movie, what the release is, its size (a scene name ran off the screen).
        StringBuilder what = new StringBuilder(dlTitle);
        for (int i = 0; i < Math.min(2, row.chips.size()); i++) what.append(i == 0 ? " · " : " ").append(row.chips.get(i));
        if (!row.size.isEmpty()) what.append(" · ").append(row.size);
        final String sent = Ui.trf("Sent to download: {name}", "name", what.toString());
        dlSending = true;
        click.open();
        announceForAccessibility(dlSendText);
        wake();
        toastLayer.invalidate();
        DOWNLOADS.execute(() -> {
            Radarr.Result r;
            try {
                r = Radarr.grab(base, key, row.guid, row.indexerId);
                if (r.state == Radarr.OK && replace != null) Radarr.remove(base, key, qbit, replace, true);   // the one it replaces goes, with its data
            } catch (Throwable t) {
                r = new Radarr.Result();
                r.state = Radarr.BAD_ANSWER;
            }
            final Radarr.Result done = r;
            handler.post(() -> {
                boolean here = dlOpen && session == dlSession;
                if (done.state == Radarr.OK) {
                    if (running) showToast(sent, NOTE_DONE);
                    if (replace != null) qRemoved.add(replace.id);
                    qExpect = SystemClock.uptimeMillis() + 90_000;   // Radarr lists it a few seconds later
                    handler.removeCallbacks(qPoll);
                    handler.postDelayed(qPoll, 2000);
                    if (here) closeDownload(false);
                } else {
                    if (running) showToast(dlFailText(done.state, done.message), NOTE_ERROR);
                    if (here) {
                        dlSending = false;
                        dlOkDown = false;
                        toastLayer.invalidate();
                    }
                }
            });
        });
    }

    private String dlFailText(int state, String message) {
        switch (state) {
            case Radarr.UNREACHABLE: return Ui.tr("Can't reach Radarr. Is it running?");
            case Radarr.UNAUTHORIZED: return Ui.tr("Radarr refused the key (radarr_key).");
            case Radarr.NOT_SET_UP: return Ui.tr("Radarr has no root folder or quality profile yet.");
            case Radarr.BAD_ANSWER: return Ui.tr("Radarr sent an answer I couldn't read.");
            default: return cut(Ui.trf("Radarr: {message}", "message", message), iMeta, 1300 * k);
        }
    }

    /** What to do about it, under the failure. */
    private static String dlFailHelp(int state) {
        switch (state) {
            case Radarr.UNREACHABLE: return Ui.tr("The computer that downloads may be off or asleep. Wake it, then try again.");
            case Radarr.UNAUTHORIZED: return Ui.tr("Copy the API key from Radarr's settings into config.properties and build again.");
            case Radarr.NOT_SET_UP: return Ui.tr("Add a root folder and a quality profile in Radarr, then try again.");
            default: return "";
        }
    }

    /** Where row `index` sits when the list is scrolled to `scrollTo` (both may be fractions). */
    private void dlRowRect(float index, float scrollTo, RectF out) {
        float top = (D_TOP + (index - scrollTo) * D_STEP) * k;
        out.set(D_LEFT * k, top, (D_LEFT + D_W) * k, top + D_ROW_H * k);
    }

    /** `text` cut with an ellipsis to `max` px. */
    private static String cut(String text, Paint paint, float max) {
        if (paint.measureText(text) <= max) return text;
        if (max <= 0) return "";
        return text.substring(0, paint.breakText(text, true, Math.max(0, max - paint.measureText("…")), null)) + "…";
    }

    private String dlRowText(int i) {
        DlRow d = dlItems.get(i);
        StringBuilder s = new StringBuilder(d.chips.length == 0 ? d.title : String.join(", ", d.chips));
        String[] parts = {d.best ? dlBestText : "", d.row.size, d.seed, d.warn, d.row.indexer};
        for (String part : parts) if (!part.isEmpty()) s.append(", ").append(part);
        return s.append(", ").append(Ui.trf("{i} of {n}", "i", i + 1, "n", dlItems.size())).toString();
    }

    private static String ageText(Releases.Row r) {
        switch (r.ageUnit) {
            case 'h': return Ui.plural("plural|one:{n} hour old|other:{n} hours old", r.ageN);
            case 'd': return Ui.plural("plural|one:{n} day old|other:{n} days old", r.ageN);
            case 'y': return Ui.plural("plural|one:{n} year old|other:{n} years old", r.ageN);
            default: return "";
        }
    }

    /** All the picker's texts, for the state it is in (when the state changes, and when the screen size does). */
    private void layoutDownload() {
        if (dlTitle == null || dName == null) return;
        dlHeader = cut(dlYear > 0 ? dlTitle + " (" + dlYear + ")" : dlTitle, dTitle, 1380 * k);
        dlMessage = dlButton = "";
        String help = "";
        dlSendText = Ui.tr("Sending…");
        dlSendX = (D_W - D_PAD) * k - dName.measureText(dlSendText);
        dlBestText = Ui.tr("Best pick");
        dlBestW = 44 * k + iChip.measureText(dlBestText) + 18 * k;
        dlItems = new ArrayList<>();
        String library = dlHasFile ? Ui.tr("Already in your library") : "";
        switch (dlState) {
            case D_LOADING:
                dlStatus = dlAsked ? Ui.tr("Asking your indexers… this can take a minute") : Ui.tr("Checking Radarr…");
                break;
            case D_LIST:
                dlResAll = Releases.offered(dlRows, 'r', "");
                dlSiteAll = Releases.offered(dlRows, 's', "");
                dlLangAll = Releases.offered(dlRows, 'l', dlOriginal);
                dlHasCam = false;
                for (Releases.Row r : dlRows) dlHasCam |= r.chips.contains(Releases.CAM);
                // A choice kept from another film that this list doesn't have is not applied, and the line says so; one site or language alone has no chip
                dlResOn = Releases.live(dlRes, dlResAll);
                dlSiteOn = dlSiteAll.size() > 1 ? Releases.live(dlSite, dlSiteAll) : "";
                dlLangOn = dlLangAll.size() > 1 ? Releases.live(dlLang, dlLangAll) : "";
                List<String> missing = new ArrayList<>();
                for (String wished : (dlRes + "," + dlSite + "," + dlLang).split(",")) {
                    if (!wished.isEmpty() && !dlResAll.contains(wished) && !dlSiteAll.contains(wished) && !dlLangAll.contains(wished)) missing.add(wished);
                }
                List<Releases.Row> shown = Releases.view(dlRows, dlResOn, dlSiteOn, dlLangOn, dlOriginal, dlNoCam, dlSort);
                dlBest = Releases.best(shown);
                dlStatus = cut((library.isEmpty() ? "" : library + " · ") + Ui.plural("plural|one:{n} release|other:{n} releases", shown.size())
                        + (missing.isEmpty() ? "" : " · " + Ui.trf("Not in this list: {names}", "names", TextUtils.join(", ", missing))), dMeta, 1380 * k);
                for (Releases.Row r : shown) dlItems.add(dlItem(r));
                layoutFilters();
                if (shown.isEmpty()) {   // the filter left nothing: the focus can only be on the chips
                    dlMessage = Ui.tr("Nothing here with these filters");
                    dlOnFilter = true;
                    dlFilter.target = 1;
                }
                break;
            case D_EMPTY:
                dlStatus = library;
                dlMessage = Ui.tr("No releases yet");
                help = Ui.tr("None of your indexers has this movie. New films usually show up a few weeks after they reach streaming.");
                dlButton = Ui.tr("Search again");
                break;
            default:
                dlStatus = "";
                dlMessage = dlFailText(dlFailState, dlFailMessage);
                help = dlFailHelp(dlFailState);
                dlButton = Ui.tr("Try again");
        }
        dlMessageX = 960 * k - iTile.measureText(dlMessage) / 2;
        dlHelp = help.isEmpty() ? null : StaticLayout.Builder.obtain(help, 0, help.length(), dSub, Math.round(940 * k))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0, 1.25f).setIncludePad(false).build();
    }

    /** The chips over the list: this list's resolutions with how many each shows, Hide CAM, the languages, the sites, the order after "Sort", Clear. */
    private void layoutFilters() {
        String[] orders = {Ui.tr("Best match"), Ui.tr("Most seeders"), Ui.tr("Smallest"), Ui.tr("Newest")};
        String at = dlFilterIndex < dlChips.size() ? dlChips.get(dlFilterIndex) : "";
        dlChips.clear();
        for (String r : dlResAll) dlChips.add("res:" + r);
        if (dlHasCam) dlChips.add(D_CAM);
        if (dlLangAll.size() > 1) dlChips.add(D_LANG);
        if (dlSiteAll.size() > 1) dlChips.add(D_SITE);
        dlChips.add(D_SORT);
        if (!(dlRes + dlSite + dlLang).isEmpty() || dlNoCam || dlSort != Releases.BEST) dlChips.add(CLEAR_FILTERS);
        dlFilterIndex = Math.max(0, dlChips.contains(at) ? dlChips.indexOf(at) : Math.min(dlFilterIndex, dlChips.size() - 1));
        float top = 204 * k, ph = 52 * k, right = (D_LEFT + D_W - 20) * k;
        for (boolean counts = true; ; counts = false) {   // the counts go when the row doesn't fit (Tamil's longer words)
            float x = (D_LEFT + 20) * k;
            for (int i = 0; i < dlChips.size(); i++) {
                String a = dlChips.get(i), label, count = "";
                boolean res = a.startsWith("res:"), list = a.equals(D_LANG) || a.equals(D_SITE) || a.equals(D_SORT);
                if (i > 0 && (a.equals(D_SORT) || a.equals(CLEAR_FILTERS) || res != dlChips.get(i - 1).startsWith("res:"))) x += 16 * k;   // groups of their own
                if (a.equals(D_SORT)) {
                    dlSortX = x + 12 * k;
                    x = dlSortX + dMeta.measureText(Ui.tr("Sort")) + 18 * k;
                }
                if (res) {
                    label = a.substring("res:".length());
                    dlFilterLit[i] = ("," + dlResOn + ",").contains("," + label + ",");
                    if (counts) count = String.valueOf(Releases.view(dlRows, label, dlSiteOn, dlLangOn, dlOriginal, dlNoCam, Releases.SEEDERS).size());
                } else if (list && !a.equals(D_SORT)) {
                    String[] on = (a.equals(D_LANG) ? dlLangOn : dlSiteOn).split(",");   // "Tamil", then "Tamil +1"
                    dlFilterLit[i] = !on[0].isEmpty();
                    label = !dlFilterLit[i] ? (a.equals(D_LANG) ? Ui.tr("All languages") : Ui.tr("All sites")) : on.length == 1 ? on[0] : on[0] + " +" + (on.length - 1);
                } else {
                    label = a.equals(D_CAM) ? Ui.tr("Hide CAM") : a.equals(D_SORT) ? orders[dlSort] : Ui.tr("filter|Clear");
                    dlFilterLit[i] = a.equals(D_CAM) ? dlNoCam : a.equals(D_SORT) && dlSort != Releases.BEST;
                }
                dlFilterLabels[i] = label;
                dlFilterCounts[i] = count;
                float text = iChip.measureText(label);
                dlFilterCountX[i] = 22 * k + text + 10 * k;
                float pw = text + 44 * k + (count.isEmpty() ? 0 : iChip.measureText(count) + 10 * k) + (list ? 26 * k : 0);   // a list's chip ends in an arrow
                dlFilterRects[i].set(x, top, x + pw, top + ph);
                x += pw + 12 * k;
            }
            if (!counts || x - 12 * k <= right) break;
        }
    }

    private DlRow dlItem(Releases.Row r) {
        DlRow d = new DlRow();
        d.row = r;
        String name = r.title.isEmpty() ? r.guid : r.title;
        float room = D_TEXT_W * k, x = 0, right = (D_W - D_PAD) * k;
        int n = r.chips.size();
        d.chips = r.chips.toArray(new String[0]);
        d.chipX = new float[n];
        d.chipW = new float[n];
        d.resolution = !r.resolution().isEmpty();
        d.best = r == dlBest;
        for (int i = 0; i < n; i++) {
            d.chipX[i] = x;
            d.chipW[i] = iChip.measureText(d.chips[i]) + 28 * k;
            x += d.chipW[i] + 10 * k;
        }
        if (n == 0) {   // a name that says nothing we know: the name itself
            d.title = cut(name, dName, room - (d.best ? dlBestW + 20 * k : 0));
            x = dName.measureText(d.title) + 14 * k;
        }
        d.bestX = x + 6 * k;
        String age = ageText(r), rest = "";
        for (String part : new String[] {r.indexer, age}) if (!part.isEmpty()) rest += (rest.isEmpty() ? "" : " · ") + part;
        if (n > 0) d.name = cut(name, dMeta, right - D_PAD * k);   // n == 0: already the row's title
        if (r.rejected) {
            d.warn = cut(Ui.trf("Radarr would skip it: {reason}", "reason", r.reason.isEmpty() ? "—" : r.reason), dMeta, room * 0.6f);
            d.warnW = dMeta.measureText(d.warn);
            rest = " · " + rest;
        }
        d.line = cut(rest, dMeta, room - d.warnW);
        d.sizeX = right - iTile.measureText(r.size);
        if (r.seeders >= 0) {
            d.seed = Ui.plural("plural|one:{n} seeder|other:{n} seeders", r.seeders);
            d.seedColor = r.seeders > 10 ? 0xFF30D158 : r.seeders > 0 ? 0xFFFF9F0A : 0xFFFF453A;   // Radarr's own thresholds
        } else {
            d.seed = r.protocol.equals("torrent") ? Ui.tr("Torrent") : Ui.tr("Usenet");
        }
        d.seedX = right - dMeta.measureText(d.seed);
        return d;
    }

    private void drawDownload(Canvas c) {
        float m = Ui.clamp(dl.value);
        if (m <= 0.001f || dlTitle == null) return;
        if (!panelApart) panelGlass(c, m, dlPanel, 0, 24);
        fill.setShader(null);
        int save = panelSave(c, m, dlPanel.left - 4, dlPanel.top - 4, dlPanel.right + 4, dlPanel.bottom + 28 * k);
        c.translate(0, (1 - m) * 24 * k);
        c.drawText(dlHeader, (D_LEFT + 20) * k, 138 * k, dTitle);
        dMeta.setColor(0xB3FFFFFF);
        c.drawText(dlStatus, (D_LEFT + 20) * k, 180 * k, dMeta);
        float left = D_LEFT * k, scrolled = dlScroll.value, pos = dlFocus.value, rad = 22 * k, onFilter = Ui.clamp(dlFilter.value);
        if (dlState == D_LIST) {   // the filter and the order: a chip at work in the filters' colour with a rim, the focused one white
            for (int i = 0; i < dlChips.size(); i++) {
                RectF r = dlFilterRects[i];
                boolean lit = dlFilterLit[i];
                float t = i == dlFilterIndex ? onFilter : 0, base = r.centerY() + Ui.halfCap(iChip);
                fill.setColor(blend(lit ? 0x297FC6D8 : 0x14FFFFFF, 0xFFFFFFFF, t));
                c.drawRoundRect(r, r.height() / 2, r.height() / 2, fill);
                if (lit && t < 0.99f) {
                    rim.setShader(null);
                    rim.setStrokeWidth(2 * k);
                    rim.setColor(Ui.alpha(ACCENT, 1 - t));
                    c.drawRoundRect(r.left + k, r.top + k, r.right - k, r.bottom - k, r.height() / 2, r.height() / 2, rim);
                }
                int ink = blend(lit ? ACCENT : 0xFFFFFFFF, lit ? 0xFF0B6F86 : L_INK, t);
                iChip.setColor(ink);
                c.drawText(dlFilterLabels[i], r.left + 22 * k, base, iChip);
                if (!dlFilterCounts[i].isEmpty()) {
                    iChip.setColor(Ui.alpha(ink, 0.55f));
                    c.drawText(dlFilterCounts[i], r.left + dlFilterCountX[i], base, iChip);
                }
                String a = dlChips.get(i);
                if (a.equals(D_LANG) || a.equals(D_SITE) || a.equals(D_SORT)) chevron(c, r.right - 26 * k, r.centerY(), 0, ink);
            }
            rim.setStrokeWidth(2.5f * k);
            dMeta.setColor(0xB3FFFFFF);
            c.drawText(Ui.tr("Sort"), dlSortX, dlFilterRects[0].centerY() + Ui.halfCap(dMeta), dMeta);
        }
        c.save();
        c.clipRect(left, 270 * k, (D_LEFT + D_W) * k, 1010 * k);
        if (dlState == D_LOADING) {   // five placeholders with the cards' loading light
            for (int i = 0; i < 5; i++) {
                dlRowRect(i, 0, tmp);
                fill.setColor(0x12FFFFFF);
                c.drawRoundRect(tmp, rad, rad, fill);
                sweep(c, tmp, rad, 0.09f);
            }
        } else if (dlState == D_LIST && !dlItems.isEmpty()) {
            int first = Math.max(0, (int) scrolled), last = Math.min(dlItems.size() - 1, (int) scrolled + 6);
            for (int i = first; i <= last; i++) {
                dlRowRect(i, scrolled, tmp);
                fill.setColor(0x12FFFFFF);
                c.drawRoundRect(tmp, rad, rad, fill);
            }
            dlRowRect(pos, scrolled, tmp);   // the one white highlight, sliding between the rows; gone while the chips have the focus
            fill.setColor(Ui.alpha(0xFFFFFFFF, 1 - onFilter));
            c.drawRoundRect(tmp, rad, rad, fill);
            for (int i = first; i <= last; i++) {
                DlRow d = dlItems.get(i);
                dlRowRect(i, scrolled, cell);
                float t = Ui.clamp(1 - Math.abs(i - pos)) * (1 - onFilter), x = left + D_PAD * k, top = cell.top, cy = top + 35 * k;
                int ink = blend(0xFFFFFFFF, L_INK, t);
                for (int j = 0; j < d.chips.length; j++) {   // what the release is: the resolution filled, the rest outlined
                    tmp.set(x + d.chipX[j], top + 16 * k, x + d.chipX[j] + d.chipW[j], top + 54 * k);
                    if (j == 0 && d.resolution) {
                        fill.setColor(ink);
                        c.drawRoundRect(tmp, 12 * k, 12 * k, fill);
                        iChip.setColor(blend(L_INK, 0xFFFFFFFF, t));
                    } else {
                        rim.setShader(null);
                        rim.setStrokeWidth(2 * k);
                        rim.setColor(blend(0x47FFFFFF, 0x40000000, t));
                        c.drawRoundRect(tmp, 12 * k, 12 * k, rim);
                        iChip.setColor(ink);
                    }
                    c.drawText(d.chips[j], tmp.left + 14 * k, cy + Ui.halfCap(iChip), iChip);
                }
                if (d.chips.length == 0) {
                    dName.setColor(ink);
                    c.drawText(d.title, x, cy + Ui.halfCap(dName), dName);
                }
                if (d.best) {   // Radarr's own first choice among the well seeded
                    tmp.set(x + d.bestX, top + 16 * k, x + d.bestX + dlBestW, top + 54 * k);
                    fill.setColor(GIVEN);
                    c.drawRoundRect(tmp, 19 * k, 19 * k, fill);
                    Symbols.draw(getContext(), c, "star", tmp.left + 24 * k, cy, 18 * k, 0xFF04220D);
                    iChip.setColor(0xFF04220D);
                    c.drawText(dlBestText, tmp.left + 44 * k, cy + Ui.halfCap(iChip), iChip);
                }
                float base = cell.bottom - 20 * k;
                dMeta.setColor(blend(0xB3FFFFFF, L_DIM, t));
                c.drawText(d.name, x, top + 86 * k, dMeta);
                if (!d.warn.isEmpty()) {
                    dMeta.setColor(blend(0xFFFFB340, 0xFF9A5B00, t));
                    c.drawText(d.warn, x, base, dMeta);
                }
                dMeta.setColor(blend(0xB3FFFFFF, L_DIM, t));
                c.drawText(d.line, x + d.warnW, base, dMeta);
                if (dlSending && i == dlIndex) {   // the row being sent: only "Sending…", the light over it
                    dName.setColor(ink);
                    c.drawText(dlSendText, left + dlSendX, top + 54 * k, dName);
                    sweep(c, cell, rad, 0.09f);
                    continue;
                }
                iTile.setColor(ink);
                c.drawText(d.row.size, left + d.sizeX, top + 52 * k, iTile);
                c.drawText(d.seed, left + d.seedX, base, dMeta);
                if (d.seedColor != 0) {   // the swarm's health as a dot: green, amber, red
                    fill.setColor(d.seedColor);
                    c.drawCircle(left + d.seedX - 18 * k, base - Ui.halfCap(dMeta), 7 * k, fill);
                }
            }
            rim.setStrokeWidth(2.5f * k);
            iTile.setColor(0xFFFFFFFF);
        }
        c.restore();
        if (!dlMessage.isEmpty()) {   // nothing to list: what happened, what to do, and the one button
            float top = dlState == D_LIST ? 560 * k : 440 * k;
            c.drawText(dlMessage, dlMessageX, top, iTile);
            if (dlHelp != null) {
                c.save();
                c.translate(960 * k - dlHelp.getWidth() / 2f, top + 34 * k);
                dlHelp.draw(c);
                c.restore();
            }
            if (!dlButton.isEmpty()) {
                float bw = iChip.measureText(dlButton) + 76 * k, by = top + 56 * k + (dlHelp == null ? 0 : dlHelp.getHeight());
                tmp.set(960 * k - bw / 2, by, 960 * k + bw / 2, by + 68 * k);
                fill.setColor(0xFFFFFFFF);
                c.drawRoundRect(tmp, 34 * k, 34 * k, fill);
                iChip.setColor(L_INK);
                c.drawText(dlButton, tmp.left + 38 * k, tmp.centerY() + Ui.halfCap(iChip), iChip);
            }
        }
        iChip.setColor(0xFFFFFFFF);
        c.restoreToCount(save);
    }

    // MARK: - Downloads: Radarr's queue as a ring on a top button, and a panel from the right listing every download

    private static boolean radarrOn() {
        return Recs.radarrOn();
    }

    /** Asks Radarr (and qBittorrent) off the UI thread; one question at a time, never without Radarr's address. */
    private void pollQueue() {
        if (!running || !Recs.radarrSetUp() || qBusy) return;   // asked while the server is off too: that is how it is seen back
        qBusy = true;
        qAt = SystemClock.uptimeMillis();
        final int session = qSession;
        final List<Downloads.Item> before = qSeen;
        final String base = Keys.radarrUrl(), key = Keys.radarr(), qbit = Keys.qbittorrentUrl();
        DOWNLOADS.execute(() -> {
            Radarr.Result r;
            try {
                r = Radarr.queue(base, key, qbit, before);
            } catch (Throwable t) {   // nothing may leave this thread: three crashes send the TV back to its own home screen
                r = new Radarr.Result();
                r.state = Radarr.BAD_ANSWER;
            }
            final Radarr.Result done = r;
            handler.post(() -> {
                if (session != qSession) return;   // the home screen was left meanwhile (pause() freed qBusy)
                qBusy = false;
                if (running) queueArrived(done);
            });
        });
    }

    private void queueArrived(Radarr.Result r) {
        int focused = qIndex < qRows.size() ? qRows.get(qIndex).it.id : -1;
        qFail = r.state;
        qFailMessage = r.message;
        Recs.radarrUp = r.state == Radarr.OK;
        if (r.state == Radarr.OK) {   // no answer: the last one seen stays, to compare with when Radarr is back
            String seen = Downloads.save(r.items);
            if (!seen.equals(ui.getString("queueSeen", ""))) ui.edit().putString("queueSeen", seen).apply();
            qSeen = r.items;
        }
        List<Downloads.Item> now = new ArrayList<>();
        for (Downloads.Item it : r.items) if (!qRemoved.contains(it.id)) now.add(it);
        queue = now;   // Radarr didn't answer: nothing is known to be downloading
        for (Downloads.Item it : r.stopped) AppLog.w("downloads: \u201c" + it.title + "\u201d is imported, its torrent is stopped");
        for (Downloads.Item it : r.ready) {
            showToast(Ui.trf("Ready in Jellyfin: {title}", "title", it.title), NOTE_DONE);
            if (it.tmdbId > 0) note(Inbox.GOT, "movie:" + it.tmdbId, it.year > 0 ? it.title + " (" + it.year + ")" : it.title);
            if (infoOpen && infoPick != null && downloadOn(infoPick) && infoPick.id == it.tmdbId) checkLibrary(infoPick);   // its Jellyfin tile, now
        }
        if (!r.ready.isEmpty() && tab < nTabs() && tabList.get(tab).watchlist) reloadTab(1);   // it is in it now; without the click of OK
        layoutQueue();
        for (int i = 0; i < qRows.size(); i++) {
            if (qRows.get(i).it.id == focused && i != qIndex) {   // the list changed under the focus: it follows its download
                qIndex = i;
                qFocus.snap(i);
                qScrollTo();
            }
        }
        handler.removeCallbacks(qPoll);
        if (qOpen) handler.postDelayed(qPoll, Q_FAST_MS);
        else if (infoQ != null || SystemClock.uptimeMillis() < qExpect) handler.postDelayed(qPoll, 5000);   // a progress on the Info page, or a release just sent
    }

    private static String leftText(int seconds) {
        int[] r = Downloads.rounded(seconds);
        if (r[1] == 'm') return Ui.plural("plural|one:{n} min left|other:{n} min left", r[0]);
        if (r[1] == 'h') return Ui.plural("plural|one:{n} hour left|other:{n} hours left", r[0]);
        return Ui.plural("plural|one:{n} day left|other:{n} days left", r[0]);
    }

    private static String stateText(Downloads.Item it) {
        switch (it.state) {
            case Downloads.DOWNLOADING: return Ui.trf("Downloading · {n}%", "n", it.percent());
            case Downloads.PAUSED: return Ui.trf("Paused · {n}%", "n", it.percent());
            case Downloads.STALLED: return Ui.trf("Stalled · {n}%", "n", it.percent());
            case Downloads.QUEUED: return Ui.tr("Queued");
            case Downloads.IMPORTING: return Ui.tr("Importing…");
            default: return Ui.tr("Failed");
        }
    }

    private static String factsText(Downloads.Item it) {
        if (it.state == Downloads.FAILED) return it.message.isEmpty() ? Ui.tr("Radarr couldn't import it") : it.message;
        if (it.state == Downloads.IMPORTING) return Ui.tr("Moving it into your library");
        StringBuilder s = new StringBuilder();
        if (it.size > 0) {
            String done = Releases.size(it.size - it.left);
            s.append(Ui.trf("{done} of {total}", "done", done.isEmpty() ? "0 MB" : done, "total", Releases.size(it.size)));
        }
        String[] more = {it.state == Downloads.STALLED ? it.message : "", Downloads.speed(it.speed), it.secondsLeft >= 0 ? leftText(it.secondsLeft) : ""};
        for (String part : more) if (!part.isEmpty()) s.append(s.length() > 0 ? " · " : "").append(part);
        return s.toString();
    }

    /** Every text of the button and the panel, for the queue as it is now (nothing is built while drawing). */
    private void layoutQueue() {
        if (dName == null) return;
        float inner = (1920 - Q_LEFT - 2 * Q_PAD - 2 * Q_IN) * k;
        List<QRow> rows = new ArrayList<>();
        long speed = 0;
        qImporting = false;
        for (Downloads.Item it : queue) {
            QRow row = new QRow();
            row.it = it;
            row.color = Q_COLORS[it.state];
            row.state = stateText(it);
            float sw = dName.measureText(row.state);
            row.stateX = Q_IN * k + inner - sw;
            row.title = cut(it.year > 0 ? it.title + " (" + it.year + ")" : it.title, dName, inner - sw - 24 * k);
            row.release = cut(it.release, dMeta, inner);
            row.facts = cut(factsText(it), dMeta, inner);
            if (it.speed > 0) speed += it.speed;
            qImporting |= it.state == Downloads.IMPORTING;
            rows.add(row);
        }
        qRows = rows;
        qOverall = Downloads.overall(queue);
        qCount = queue.size() > 1 ? String.valueOf(queue.size()) : "";
        qSummary = qFail != Radarr.OK ? dlFailText(qFail, qFailMessage) : queue.isEmpty() ? Ui.tr("Nothing is downloading")
                : Ui.plural("plural|one:{n} download|other:{n} downloads", queue.size()) + (speed > 0 ? " · " + Downloads.speed(speed) : "");
        boolean shown = !lightButtons.isEmpty() && lightButtons.get(0).kind == HomeApps.DOWNLOADS;
        if (shown == queue.isEmpty()) setLightButtons(HomeApps.topButtons());   // the button comes with the first download and goes with the last
        if (!queue.isEmpty()) lightButtons.get(0).label = qOverall >= 0 ? Ui.trf("Downloads · {n}%", "n", qOverall) : Ui.tr("Downloads");
        status.invalidate();
        if (qIndex >= qRows.size()) {
            qIndex = Math.max(0, qRows.size() - 1);
            qFocus.target = qIndex;
            qScrollTo();
        }
        if (qMenuOpen) {   // the menu's download, as it is now; gone: the menu closes
            Downloads.Item still = null;
            for (Downloads.Item it : queue) if (it.id == qMenuItem.id) still = it;
            if (still == null) closeQMenu();
            else qMenuItem = still;
        }
        if (qOpen) {
            wake();
            toastLayer.invalidate();
        }
        if (infoOpen && infoPick != null && infoActions.contains(DOWNLOAD)) {   // the Download pill follows its download
            infoQ = queueItem(infoPick);
            layoutInfoPills();
            wake();
            invalidateOverlays();
        }
    }

    /** The panel, on the download of the movie `tmdbId` when it has one. */
    private void openQueue(int tmdbId) {
        if (qOpen) return;
        qOpen = true;
        q.target = 1;
        qOkDown = qMenuOpen = false;
        qMenu.snap(0);
        qIndex = 0;
        for (int i = 0; i < qRows.size(); i++) if (tmdbId > 0 && qRows.get(i).it.tmdbId == tmdbId) qIndex = i;
        qFocus.snap(qIndex);
        qScroll.snap(0);
        qScrollTo();
        qScroll.snap(qScroll.target);
        pollQueue();   // fresh numbers now, then every few seconds while it is open
        handler.removeCallbacks(qPoll);
        handler.postDelayed(qPoll, Q_FAST_MS);
        announceForAccessibility(Ui.tr("Downloads") + ". " + qSummary + (qRows.isEmpty() ? "" : ". " + qRowText(qIndex)));
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    /** Back, Home, or another page taking over. `quiet`: the caller makes the sound. */
    private void closeQueue(boolean quiet) {
        qOpen = qMenuOpen = qOkDown = false;
        q.target = 0;
        qMenu.target = 0;
        handler.removeCallbacks(qPoll);
        if (!quiet && running) click.move();
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    private String qRowText(int i) {
        QRow d = qRows.get(i);
        return d.title + ", " + d.state + (d.facts.isEmpty() ? "" : ", " + d.facts) + ", " + Ui.trf("{i} of {n}", "i", i + 1, "n", qRows.size());
    }

    /** The smallest scroll that keeps the focused row among the four whole ones. */
    private void qScrollTo() {
        float first = qScroll.target;
        if (qIndex < first) first = qIndex;
        else if (qIndex > first + 3) first = qIndex - 3;
        qScroll.target = Math.max(0, first);
    }

    private void qRowRect(float index, float scrollTo, RectF out) {
        float top = (Q_TOP + (index - scrollTo) * Q_STEP) * k;
        out.set((Q_LEFT + Q_PAD - Q_IN / 2) * k, top, (1920 - Q_PAD + Q_IN / 2) * k, top + Q_ROW_H * k);
    }

    private boolean qKey(KeyEvent e, boolean down) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    int d = code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                    if (qMenuOpen) {
                        int to = Math.max(0, Math.min(qActions.size() - 1, qMenuIndex + d));
                        if (to != qMenuIndex) {
                            qMenuIndex = to;
                            qMenuFocus.target = to;
                            click.move();
                            announceForAccessibility(qLabels.get(to));
                            wake();
                        }
                    } else if (!qRows.isEmpty()) {
                        int to = Math.max(0, Math.min(qRows.size() - 1, qIndex + d));
                        if (to != qIndex) {
                            qIndex = to;
                            qFocus.target = to;
                            qScrollTo();
                            click.move();
                            announceForAccessibility(qRowText(to));
                            wake();
                        }
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) qOkDown = true;   // the OK that opened the panel came up before it: it never acts
                } else {
                    if (qOkDown && !e.isCanceled()) {
                        if (qMenuOpen) qAct();
                        else if (qIndex < qRows.size()) openQMenu(qRows.get(qIndex).it);
                    }
                    qOkDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) {
                    if (qMenuOpen && qConfirm) {   // from "are you sure" back to the choices
                        fillQMenu(false);
                        click.move();
                    } else if (qMenuOpen) {
                        closeQMenu();
                        click.move();
                    } else {
                        closeQueue(false);
                    }
                }
                return true;
            default:
                return false;
        }
    }

    private void openQMenu(Downloads.Item it) {
        qMenuItem = it;
        qMenuOpen = true;
        qMenu.target = 1;
        fillQMenu(false);
        click.open();
    }

    private void closeQMenu() {
        qMenuOpen = false;
        qMenu.target = 0;
        wake();
        toastLayer.invalidate();
    }

    private void qChoice(String action, String label, String symbol) {
        qActions.add(action);
        qLabels.add(label);
        qSymbols.add(symbol);
    }

    /** What OK on a download offers; `confirm`: the step after Remove, the safe answer first. */
    private void fillQMenu(boolean confirm) {
        Downloads.Item it = qMenuItem;
        boolean pausable = !Keys.qbittorrentUrl().isEmpty() && it.inClient && it.transferring();
        qConfirm = confirm;
        qActions.clear();
        qLabels.clear();
        qSymbols.clear();
        if (confirm) {
            qChoice(Q_CANCEL, it.transferring() ? Ui.tr("Keep downloading") : Ui.tr("Cancel"), "close");
            // Kept data goes on downloading in qBittorrent unless it can be stopped there first.
            if (pausable || !it.transferring()) qChoice(Q_KEEP, Ui.tr("Remove, keep the data on the computer"), "delete");
            qChoice(Q_DELETE, Ui.tr("Remove and delete the data"), "delete");
            qMenuSub = it.size > it.left ? Ui.trf("{size} downloaded so far", "size", Releases.size(it.size - it.left)) : "";
        } else {
            if (pausable && it.state == Downloads.PAUSED) qChoice(Q_RESUME, Ui.tr("Resume"), "play");
            else if (pausable) qChoice(Q_PAUSE, Ui.tr("Pause"), "pause");
            if (pausable && (it.state == Downloads.STALLED || it.state == Downloads.QUEUED)) qChoice(Q_FORCE, Ui.tr("Start now"), "bolt");
            if (it.tmdbId > 0 && it.state != Downloads.IMPORTING) {   // the picker again; the one chosen there takes this one's place
                qChoice(Q_ANOTHER, it.state == Downloads.FAILED ? Ui.tr("Try another release") : Ui.tr("Pick another release"), "swap");
            }
            qChoice(Q_REMOVE, Ui.tr("Remove…"), "delete");
            qMenuSub = stateText(it);
        }
        float mw = (confirm ? 780 : 620) * k, mh = (150 + qActions.size() * Q_PILL_STEP + 22) * k;
        qMenuRect.set((w - mw) / 2, (h - mh) / 2, (w + mw) / 2, (h + mh) / 2);
        String title = confirm ? Ui.trf("Remove {title}?", "title", it.title) : it.title;
        qMenuTitle = cut(title, iTile, mw - 92 * k);
        qMenuIndex = 0;
        qMenuFocus.snap(0);
        announceForAccessibility(qMenuTitle + ". " + qLabels.get(0));
        wake();
        toastLayer.invalidate();
    }

    private void qAct() {
        if (qMenuIndex >= qActions.size() || qMenuItem == null) return;
        final String a = qActions.get(qMenuIndex);
        final Downloads.Item it = qMenuItem;
        click.open();
        if (a.equals(Q_REMOVE)) {
            fillQMenu(true);
            return;
        }
        closeQMenu();
        if (a.equals(Q_CANCEL)) return;
        if (a.equals(Q_ANOTHER)) {
            closeQueue(true);
            openDownload(it.tmdbId, it.title, it.year, it, infoPick != null && infoPick.id == it.tmdbId ? infoPick.lang : "");
            return;
        }
        // What the TV shows at once; the next answer from Radarr confirms it.
        if (a.equals(Q_KEEP) || a.equals(Q_DELETE)) {
            qRemoved.add(it.id);
            List<Downloads.Item> now = new ArrayList<>(queue);
            now.remove(it);
            queue = now;
        } else {
            it.state = a.equals(Q_PAUSE) ? Downloads.PAUSED : Downloads.DOWNLOADING;
            it.speed = it.secondsLeft = -1;
        }
        layoutQueue();
        final String base = Keys.radarrUrl(), key = Keys.radarr(), qbit = Keys.qbittorrentUrl();
        DOWNLOADS.execute(() -> {
            Radarr.Result r;
            try {
                if (a.equals(Q_KEEP) || a.equals(Q_DELETE)) r = Radarr.remove(base, key, qbit, it, a.equals(Q_DELETE));
                else r = Radarr.torrent(qbit, it.hash, a.equals(Q_PAUSE) ? Radarr.STOP : a.equals(Q_RESUME) ? Radarr.START : Radarr.FORCE);
            } catch (Throwable t) {
                r = new Radarr.Result();
                r.state = Radarr.BAD_ANSWER;
            }
            final Radarr.Result done = r;
            handler.post(() -> {
                if (!running) return;
                boolean removal = a.equals(Q_KEEP) || a.equals(Q_DELETE);
                if (done.state != Radarr.OK) {
                    if (removal) qRemoved.remove(it.id);
                    showToast(removal || done.state != Radarr.UNREACHABLE ? dlFailText(done.state, done.message) : Ui.tr("Can't reach qBittorrent. Is it running?"), NOTE_ERROR);
                } else if (removal) {
                    showToast(Ui.trf("Removed: {title}", "title", it.title), NOTE_DONE);
                }
                handler.removeCallbacks(qPoll);
                handler.postDelayed(qPoll, 800);   // the truth, once Radarr and qBittorrent have taken it in
            });
        });
    }

    /** The panel layer: the dim and the glass of the one open panel (two crossing over draw their own, in the toast layer). */
    private void drawPanel(Canvas c) {
        if (!panelApart || dName == null) return;
        float d = Ui.clamp(dl.value);
        if (d > 0.001f) panelGlass(c, d, dlPanel, 0, 24);
        else if (fp.value > 0.001f) panelGlass(c, Ui.clamp(fp.value), fPanel, 80, 0);
        else panelGlass(c, Math.max(Ui.clamp(q.value), Ui.clamp(n.value)), qPanel, 80, 0);
    }

    /** A panel's back: the screen dimmed, then its glass, `m` opaque and (`dx`, `dy`) away from its place as it comes in. */
    private void panelGlass(Canvas c, float m, RectF r, float dx, float dy) {
        fill.setShader(null);
        fill.setColor(Ui.alpha(0xFF000000, 0.62f * m));
        if (r != fPanel) c.drawRect(screen, fill);   // the cards change as the filters do: no dim over them
        // See-through: a lighter tint over the frost, and a little of what is behind the panel itself.
        int save = c.saveLayerAlpha(r.left - 4, r.top - 4, w, r.bottom + 28 * k, Math.round(255 * 0.98f * m));
        c.translate((1 - m) * dx * k, (1 - m) * dy * k);
        scene.glass(c, r, 44 * k, SMOKE, 0.73f, 0, 0, 0.02f, 1);
        c.restoreToCount(save);
    }

    /** What a panel holds fades with it (`m`) inside these bounds; fully open, a plain clip: no offscreen copy on every frame. */
    private int panelSave(Canvas c, float m, float left, float top, float right, float bottom) {
        if (m < 0.999f) return c.saveLayerAlpha(left, top, right, bottom, Math.round(255 * m));
        int save = c.save();
        c.clipRect(left, top, right, bottom);
        return save;
    }

    private void drawQueue(Canvas c) {
        float m = Ui.clamp(q.value);
        if (m <= 0.001f || dName == null) return;
        if (!panelApart) panelGlass(c, m, qPanel, 80, 0);
        fill.setShader(null);
        int save = panelSave(c, m, qPanel.left - 4, 0, w, h);
        c.translate((1 - m) * 80 * k, 0);
        float left = (Q_LEFT + Q_PAD) * k;
        c.drawText(Ui.tr("Downloads"), left, 112 * k, dTitle);
        dMeta.setColor(0xB3FFFFFF);
        c.drawText(qSummary, left, 156 * k, dMeta);
        float scrolled = qScroll.value, pos = qFocus.value, rad = 26 * k, bh = 8 * k;
        c.save();
        c.clipRect(qPanel.left, 180 * k, w, h);
        int first = Math.max(0, (int) scrolled), last = Math.min(qRows.size() - 1, (int) scrolled + 5);
        for (int i = first; i <= last; i++) {
            qRowRect(i, scrolled, tmp);
            fill.setColor(0x12FFFFFF);
            c.drawRoundRect(tmp, rad, rad, fill);
        }
        if (!qRows.isEmpty()) {   // the one white highlight, sliding between the rows
            qRowRect(pos, scrolled, tmp);
            fill.setColor(0xFFFFFFFF);
            c.drawRoundRect(tmp, rad, rad, fill);
        }
        for (int i = first; i <= last; i++) {
            QRow d = qRows.get(i);
            qRowRect(i, scrolled, cell);
            float t = Ui.clamp(1 - Math.abs(i - pos)), x = cell.left + Q_IN * k, right = cell.right - Q_IN * k;
            int color = blend(d.color, 0xFF000000, 0.36f * t);   // darker on the white row
            dName.setColor(blend(0xFFFFFFFF, L_INK, t));
            c.drawText(d.title, x, cell.top + 48 * k, dName);
            dName.setColor(color);
            c.drawText(d.state, cell.left + d.stateX, cell.top + 48 * k, dName);
            dMeta.setColor(blend(0xB3FFFFFF, L_DIM, t));
            c.drawText(d.release, x, cell.top + 84 * k, dMeta);
            tmp.set(x, cell.top + 104 * k, right, cell.top + 104 * k + bh);
            fill.setColor(blend(0x2EFFFFFF, 0x24000000, t));
            c.drawRoundRect(tmp, bh / 2, bh / 2, fill);
            boolean importing = d.it.state == Downloads.IMPORTING;
            float p = importing ? 1 : d.it.percent() / 100f;
            if (p > 0) {
                tmp.right = x + Math.max(bh, (right - x) * p);
                fill.setColor(color);
                c.drawRoundRect(tmp, bh / 2, bh / 2, fill);
                if (importing) sweep(c, tmp, bh / 2, 0.7f);   // no amount to show: the bar is full and a light runs along it
            }
            if (d.it.state == Downloads.FAILED) dMeta.setColor(blend(0xFFFF8A80, 0xFFB3261E, t));
            c.drawText(d.facts, x, cell.top + 148 * k, dMeta);
        }
        c.restore();
        c.restoreToCount(save);
        drawQMenu(c);
    }

    /** A download's choices: pills one under the other on dark glass, in the middle of the screen. */
    private void drawQMenu(Canvas c) {
        float m = Ui.clamp(qMenu.value);
        if (m <= 0.001f || qMenuItem == null) return;
        fill.setShader(null);
        fill.setColor(Ui.alpha(0xFF000000, 0.5f * m));
        c.drawRect(screen, fill);
        int save = c.saveLayerAlpha(qMenuRect.left - 30 * k, qMenuRect.top - 30 * k, qMenuRect.right + 30 * k, qMenuRect.bottom + 60 * k, Math.round(255 * m));
        c.translate(0, (1 - m) * 16 * k);
        scene.glass(c, qMenuRect, 40 * k, SMOKE, 0.9f, 0, 0, 0.02f, 1);
        float left = qMenuRect.left + 34 * k, right = qMenuRect.right - 34 * k, top = qMenuRect.top + 128 * k, ph = Q_PILL * k, pos = qMenuFocus.value;
        c.drawText(qMenuTitle, left + 12 * k, qMenuRect.top + 66 * k, iTile);
        dMeta.setColor(0xB3FFFFFF);
        c.drawText(qMenuSub, left + 12 * k, qMenuRect.top + 104 * k, dMeta);
        for (int i = 0; i < qActions.size(); i++) {
            tmp.set(left, top + i * Q_PILL_STEP * k, right, top + i * Q_PILL_STEP * k + ph);
            fill.setColor(0x14FFFFFF);
            c.drawRoundRect(tmp, ph / 2, ph / 2, fill);
        }
        tmp.set(left - 8 * k, top + pos * Q_PILL_STEP * k - 2 * k, right + 8 * k, top + pos * Q_PILL_STEP * k + ph + 2 * k);
        fill.setColor(0xFFFFFFFF);
        c.drawRoundRect(tmp, tmp.height() / 2, tmp.height() / 2, fill);
        for (int i = 0; i < qActions.size(); i++) {
            float t = Ui.clamp(1 - Math.abs(i - pos)), cy = top + i * Q_PILL_STEP * k + ph / 2;
            String a = qActions.get(i);
            boolean danger = a.equals(Q_REMOVE) || a.equals(Q_KEEP) || a.equals(Q_DELETE);
            int ink = blend(danger ? 0xFFFF8A80 : 0xFFFFFFFF, danger ? 0xFFB3261E : L_INK, t);
            Symbols.draw(getContext(), c, qSymbols.get(i), left + 40 * k, cy, 26 * k, ink);
            iChip.setColor(ink);
            c.drawText(qLabels.get(i), left + 72 * k, cy + Ui.halfCap(iChip), iChip);
        }
        iChip.setColor(0xFFFFFFFF);
        c.restoreToCount(save);
    }

    // MARK: - Notifications: the bell among the top buttons while there are some, with how many are unread; its panel from the right

    private String countText() {
        int unread = Inbox.unread(inbox);
        return unread == 0 ? "" : unread > 9 ? "9+" : String.valueOf(unread);
    }

    /** Something to tell: first in the list, unread. */
    private void note(String kind, String key, String title) {
        inbox = Inbox.add(inbox, kind, key, title, System.currentTimeMillis());
        saveInbox();
    }

    /** After every change: kept, the bell and its count, the panel's texts. */
    private void saveInbox() {
        ui.edit().putString("inbox", Inbox.write(inbox)).apply();
        nCount = countText();
        setLightButtons(HomeApps.topButtons());   // the bell comes with the first notification and goes with the last; its name has the count
        layoutInbox();
        status.invalidate();
        if (nOpen) {
            wake();
            toastLayer.invalidate();
        }
    }

    private static String agoText(long ms) {
        long min = Math.max(1, ms / 60_000);
        if (min < 60) return Ui.trf("{n} min ago", "n", min);
        if (min < 48 * 60) return Ui.trf("{n} h ago", "n", min / 60);
        return Ui.plural("plural|one:{n} day ago|other:{n} days ago", (int) (min / (24 * 60)));
    }

    private void layoutInbox() {
        if (dName == null || iChip == null) return;
        float inner = (1920 - Q_LEFT - 2 * Q_PAD - 2 * Q_IN) * k - 160 * k;   // room for the kind's icon and the Clear button
        int count = inbox.size();
        String[] titles = new String[count], lines = new String[count];
        long now = System.currentTimeMillis();
        for (int i = 0; i < count; i++) {
            Inbox.Note o = inbox.get(i);
            titles[i] = cut(o.title, dName, inner);
            String what = Inbox.GOT.equals(o.kind) ? Ui.tr("Downloaded · ready in Jellyfin")
                    : Inbox.UPDATE.equals(o.kind) ? Ui.tr("New version · OK shows where to get it")
                    : o.episode > 0 ? newEpisodes(o.count) + " · " + Ui.trf("S{s} E{e}", "s", o.episode / 10000, "e", o.episode % 10000) : Ui.tr("Out now");
            lines[i] = cut(what + " · " + agoText(now - o.at), dMeta, inner);
        }
        nTitles = titles;
        nLines = lines;
        int unread = Inbox.unread(inbox);
        nSummary = unread > 0 ? Ui.plural("plural|one:{n} new|other:{n} new", unread) : Ui.tr("Nothing new");
        nClearAll = Ui.tr("Clear all");
        nClearOne = Ui.tr("inbox|Clear");
        float pw = iChip.measureText(nClearAll) + 44 * k, right = (1920 - Q_PAD) * k;
        nAllRect.set(right - pw, 78 * k, right, 130 * k);
        if (nIndex >= count) {
            nIndex = Math.max(0, count - 1);
            nFocus.target = nIndex;
            nScrollTo();
        }
    }

    private void openInbox() {
        if (nOpen) return;
        nOpen = true;
        n.target = 1;
        nOkDown = nOnClear = nOnAll = false;
        nIndex = 0;
        nClear.snap(0);
        for (String symbol : new String[] {"check", "bell"}) Symbols.warm(getContext(), symbol, 26 * k);
        nFocus.snap(0);
        nScroll.snap(0);
        layoutInbox();   // the times, as they are now
        Symbols.warm(getContext(), "close", 24 * k);
        announceForAccessibility(Ui.tr("Notifications") + ". " + nSummary + (nTitles.length == 0 ? "" : ". " + nFocusText()));
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    private void closeInbox(boolean quiet) {
        nOpen = nOkDown = false;
        n.target = 0;
        if (!quiet && running) click.move();
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    private String nFocusText() {
        if (nOnAll) return nClearAll;
        if (nIndex >= nTitles.length) return "";
        String row = nTitles[nIndex] + ", " + nLines[nIndex];
        return nOnClear ? Ui.tr("inbox|Clear") + ", " + row : row;
    }

    /** The smallest scroll that keeps the focused row among the six whole ones. */
    private void nScrollTo() {
        float first = nScroll.target;
        if (nIndex < first) first = nIndex;
        else if (nIndex > first + 5) first = nIndex - 5;
        nScroll.target = Math.max(0, first);
    }

    private void nRowRect(float index, float scrollTo, RectF out) {
        float top = (N_TOP + (index - scrollTo) * N_STEP) * k;
        out.set((Q_LEFT + Q_PAD - Q_IN / 2) * k, top, (1920 - Q_PAD + Q_IN / 2) * k, top + N_ROW_H * k);
    }

    private void nMoved() {
        nClear.target = nOnClear ? 1 : 0;
        click.move();
        announceForAccessibility(nFocusText());
        wake();
        toastLayer.invalidate();
    }

    private boolean nKey(KeyEvent e, boolean down) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    boolean downward = code == KeyEvent.KEYCODE_DPAD_DOWN;
                    if (nOnAll) {
                        if (downward && !inbox.isEmpty()) {
                            nOnAll = false;
                            nMoved();
                        }
                    } else if (!downward && nIndex == 0) {   // above the first: Clear all
                        if (e.getRepeatCount() == 0) {
                            nOnAll = true;
                            nOnClear = false;
                            nMoved();
                        }
                    } else {
                        int to = Math.max(0, Math.min(inbox.size() - 1, nIndex + (downward ? 1 : -1)));
                        if (to != nIndex) {
                            nIndex = to;
                            nFocus.target = to;
                            nScrollTo();
                            nMoved();
                        }
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (down && !nOnAll && !inbox.isEmpty() && right != nOnClear) {   // Right: the row's Clear; Left: back on the row
                    nOnClear = right;
                    nMoved();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) nOkDown = true;   // the OK that opened the panel came up before it: it never acts
                } else {
                    if (nOkDown && !e.isCanceled()) nOk();
                    nOkDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) closeInbox(false);
                return true;
            default:
                return false;
        }
    }

    /** Clear all, one row's Clear, or the row: its title's Info page, and the notification read. */
    private void nOk() {
        click.open();
        if (nOnAll) {
            inbox = new ArrayList<>();
            saveInbox();
            closeInbox(true);
            return;
        }
        if (nIndex >= inbox.size()) return;
        if (nOnClear) {
            List<Inbox.Note> now = new ArrayList<>(inbox);
            now.remove(nIndex);
            inbox = now;
            saveInbox();
            if (inbox.isEmpty()) closeInbox(true);
            else announceForAccessibility(nFocusText());
            return;
        }
        Inbox.Note o = inbox.get(nIndex);
        o.readAt = System.currentTimeMillis();   // read: it goes by itself a week from now
        saveInbox();
        closeInbox(true);
        if (Inbox.UPDATE.equals(o.kind)) {   // its QR code
            activity.startActivity(new Intent(activity, SettingsActivity.class).putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        final String key = o.key, title = o.title;
        final int episode = o.episode;
        LOADER.execute(() -> {
            Recs.Pick p;
            try {
                p = recs.pick(key);
            } catch (Throwable t) {   // nothing may leave this thread: three crashes send the TV back to its own home screen
                p = null;
            }
            final Recs.Pick found = p;
            handler.post(() -> {
                if (!running) return;
                if (found == null) showToast(Ui.trf("Couldn't open {app}.", "app", title), NOTE_ERROR);
                else if (episode > 0) recs.details(found, full -> {   // where to play it, too
                    if (!running || infoOpen) return;
                    openInfo(full != null ? full : found);
                    wantEpisode(episode);
                });
                else if (!infoOpen) openInfo(found);
            });
        });
    }

    private void drawInbox(Canvas c) {
        float m = Ui.clamp(n.value);
        if (m <= 0.001f || dName == null) return;
        if (!panelApart) panelGlass(c, m, qPanel, 80, 0);
        fill.setShader(null);
        int save = panelSave(c, m, qPanel.left - 4, 0, w, h);
        c.translate((1 - m) * 80 * k, 0);
        float left = (Q_LEFT + Q_PAD) * k;
        c.drawText(Ui.tr("Notifications"), left, 112 * k, dTitle);
        dMeta.setColor(Inbox.unread(inbox) > 0 ? 0xFF64D2FF : 0xB3FFFFFF);   // something new: in blue
        c.drawText(nSummary, left, 156 * k, dMeta);
        fill.setColor(nOnAll ? N_RED : 0x24FFFFFF);   // what removes is red under the focus
        c.drawRoundRect(nAllRect, nAllRect.height() / 2, nAllRect.height() / 2, fill);
        c.drawText(nClearAll, nAllRect.left + 22 * k, nAllRect.centerY() + Ui.halfCap(iChip), iChip);
        // On a row's Clear (cl) the row stays lit, dimmer, and its button opens into a red "Clear" pill.
        float scrolled = nScroll.value, pos = nFocus.value, rad = 26 * k, cl = Ui.clamp(nClear.value), white = nOnAll ? 0 : 1 - cl;
        c.save();
        c.clipRect(qPanel.left, 180 * k, w, h);
        int count = Math.min(nTitles.length, inbox.size());
        int first = Math.max(0, (int) scrolled), last = Math.min(count - 1, (int) scrolled + 7);
        for (int i = first; i <= last; i++) {
            nRowRect(i, scrolled, tmp);
            fill.setColor(0x12FFFFFF);
            c.drawRoundRect(tmp, rad, rad, fill);
        }
        if (count > 0 && !nOnAll) {   // the one highlight, sliding between the rows
            nRowRect(pos, scrolled, tmp);
            fill.setColor(blend(0x30FFFFFF, 0xFFFFFFFF, white));
            c.drawRoundRect(tmp, rad, rad, fill);
        }
        float clearW = iChip.measureText(nClearOne);
        for (int i = first; i <= last; i++) {
            nRowRect(i, scrolled, cell);
            Inbox.Note o = inbox.get(i);
            float near = Ui.clamp(1 - Math.abs(i - pos)), t = white * near, ix = cell.left + Q_IN * k + 30 * k, x = ix + 46 * k;
            // Its kind, in colour while unread: downloaded (green check), out now (orange bell)
            boolean got = Inbox.GOT.equals(o.kind), unread = o.readAt == 0;
            fill.setColor(unread ? (got ? N_GOT : N_OUT) : blend(0x1FFFFFFF, 0x14000000, t));
            c.drawCircle(ix, cell.centerY(), 26 * k, fill);
            Symbols.draw(getContext(), c, got ? "check" : "bell", ix, cell.centerY(), 26 * k, unread ? 0xFF04220D : blend(0x99FFFFFF, L_DIM, t));
            dName.setColor(blend(unread ? 0xFFFFFFFF : 0xB3FFFFFF, L_INK, t));
            c.drawText(nTitles[i], x, cell.top + 50 * k, dName);
            dMeta.setColor(blend(0xB3FFFFFF, L_DIM, t));
            c.drawText(nLines[i], x, cell.top + 88 * k, dMeta);
            float on = i == nIndex && !nOnAll ? cl : 0, cx = cell.right - Q_IN * k - 28 * k, cy = cell.centerY(), r = (30 + 4 * on) * k;
            tmp.set(cx - r - on * (clearW + 26 * k), cy - r, cx + r, cy + r);
            fill.setColor(blend(blend(0x1FFFFFFF, 0x14000000, t), N_RED, on));
            c.drawRoundRect(tmp, r, r, fill);
            if (on > 0.5f) {
                iChip.setAlpha(Math.round(255 * (on - 0.5f) * 2));
                c.drawText(nClearOne, tmp.left + 24 * k, cy + Ui.halfCap(iChip), iChip);
                iChip.setAlpha(255);
            }
            Symbols.draw(getContext(), c, "close", cx, cy, 24 * k, blend(blend(0xFFFFFFFF, L_INK, t), 0xFFFFFFFF, on));
        }
        c.restore();
        c.restoreToCount(save);
    }

    // MARK: - Search page: the remote's Assistant button (or the magnifier left of the tabs) opens it, by voice or
    // with the TV's keyboard; the results open the title in its app, like the cards

    private void layoutSearch() {
        float fw = S_FIELD_W * k, fh = S_FIELD_H * k, b = fh, gap = 20 * k;   // the mic as tall as the field: their tops and bottoms line up
        float left = (w - fw - gap - b) / 2, top = S_FIELD_TOP * k;
        fieldRect.set(left, top, left + fw, top + fh);
        micRect.set(fieldRect.right + gap, fieldRect.centerY() - b / 2, fieldRect.right + gap + b, fieldRect.centerY() + b / 2);
        layoutSearchPills();
        clearRect.set(micRect.right + gap, micRect.top, micRect.right + gap + b, micRect.bottom);
        snap(fieldRect);
        snap(micRect);
        snap(clearRect);
    }

    /** The two drop-downs under the field, left-aligned with it, as wide as their choice (it changes: laid out again then). */
    private void layoutSearchPills() {
        float top = (S_FIELD_TOP + S_FIELD_H + 22) * k, ph = S_PILL_H * k, extra = 2 * 26 * k + 30 * k;   // the padding and the chevron
        sPill.setTextSize(28 * k);
        kindRect.set(fieldRect.left, top, fieldRect.left + sPill.measureText(kindLabel()) + extra, top + ph);
        langRect.set(kindRect.right + 16 * k, top, kindRect.right + 16 * k + sPill.measureText(langLabel()) + extra, top + ph);
        genreRect.set(langRect.right + 16 * k, top, langRect.right + 16 * k + sPill.measureText(searchGenreLabel()) + extra, top + ph);
        snap(kindRect);
        snap(langRect);
        snap(genreRect);
        // The recent searches: one line under their heading, as many as fit the grid's width.
        List<String> all = recs.recentSearches();
        recents = new ArrayList<>();
        float x = fieldRect.left, right = fieldRect.left + (S_COLS * S_W + (S_COLS - 1) * S_GAP) * k, rt = (S_GRID_TOP + 30) * k;
        float extraR = 2 * 26 * k + Symbols.width(getContext(), "search", 22 * k) + 12 * k;
        for (int i = 0; i < all.size() && i < recentRects.length; i++) {
            float wi = Math.min(sPill.measureText(all.get(i)) + extraR, 420 * k);
            if (x + wi > right) break;
            recentRects[i].set(x, rt, x + wi, rt + ph);
            snap(recentRects[i]);
            recents.add(all.get(i));
            x += wi + 16 * k;
        }
    }

    /** The recent searches show while the field is empty and nothing is found. */
    private boolean showRecents() {
        return !recents.isEmpty() && field.getText().toString().trim().isEmpty() && (results.isEmpty() || suggesting());
    }

    /** The grid holds the popular titles (nothing was searched yet), under their own heading. */
    private boolean suggesting() {
        return !results.isEmpty() && recs.resultsQuery().isEmpty();
    }

    /** Where the grid starts: lower under "Popular now", lower still under the recent searches. */
    private float gridTop() {
        return S_GRID_TOP + (suggesting() ? showRecents() ? 188 : 44 : 0);
    }

    /** Opens the page (over the home screen, like All Apps); `voice` also starts listening at once. */
    private void openSearch(boolean voice) {
        wake();
        if (menuOpen) closeMenu();
        if (reordering) cancelReorder(true);
        if (drawerOpen) closeDrawer();
        if (sheetOpen) closeSheet();
        sheetIsSearch = true;
        searchOpen = true;
        sZone = S_FIELD;
        sIndex = 0;
        sScroll.snap(0);
        recs.search(field.getText().toString());   // no words: the popular titles, as the tabs have them now; words: closing stopped their details
        updateResults();
        retargetSearch(true);
        retarget(false);
        sheet.target = 1;
        searchDirty = true;
        click.open();
        spoken.focusMoved();
        if (voice) handler.postDelayed(() -> { if (searchOpen && !listening && sZone == S_FIELD) startVoice(); }, VOICE_AFTER_MS);   // Back meanwhile: nothing starts
    }

    /** Back in a name's search: the page the name was on (with the pages behind it), over Search as it was before, or closed if it wasn't open. */
    private void searchGoBack() {
        NameBack b = nameBack.remove(nameBack.size() - 1);
        if (b.query == null) {
            closeSearch();
        } else {
            searchFor(b.query);
            layoutSearchPills();
        }
        openInfo(b.pick, b.inRow);
        infoBack.addAll(b.pages);
        if (b.name >= 0 && b.name < nameCount) focusName(b.name);
    }

    private void closeSearch() {
        nameBack.clear();
        if (listening) stopListening();
        hideKeyboard();
        searchOpen = false;
        jumpToResults = false;
        handler.removeCallbacks(runSearch);
        recs.stopSearch();
        sheet.target = 0;
        retarget(false);
        spoken.focusMoved();
    }

    private void retargetSearch(boolean snap) {
        if (sZone == S_CLEAR && !canClear()) sZone = S_FIELD;   // nothing left to clear: the button is gone
        fieldFocus.target = searchOpen && sZone == S_FIELD ? 1 : 0;
        micFocus.target = searchOpen && sZone == S_MIC ? 1 : 0;
        clearFocus.target = searchOpen && sZone == S_CLEAR ? 1 : 0;
        if (sZone == S_RECENT && (!showRecents() || sIndex >= recents.size())) {
            sZone = S_FIELD;
            sIndex = 0;
        }
        for (int i = 0; i < recentFocus.length; i++) recentFocus[i].target = searchOpen && sZone == S_RECENT && sIndex == i ? 1 : 0;
        kindFocus.target = searchOpen && sZone == S_KIND ? 1 : 0;
        langFocus.target = searchOpen && sZone == S_LANG ? 1 : 0;
        genreFocus.target = searchOpen && sZone == S_GENRE ? 1 : 0;
        if (snap) {
            genreFocus.snap(genreFocus.target);
            kindFocus.snap(kindFocus.target);
            langFocus.snap(langFocus.target);
            fieldFocus.snap(fieldFocus.target);
            micFocus.snap(micFocus.target);
            clearFocus.snap(clearFocus.target);
        }
        aim(resultFocus, searchOpen && sZone == S_RESULTS ? sIndex : -1, snap);
        resultsLit.target = sZone == S_RESULTS ? 1 : 0.65f;
        if (snap) resultsLit.snap(resultsLit.target);
        int rows = Math.max(1, (results.size() + S_COLS - 1) / S_COLS);
        int visible = 1;   // one row of posters fits whole; the next shows its top
        int r = sZone == S_RESULTS ? sIndex / S_COLS : 0;
        float target = sScroll.target;
        if (r < target) target = r;
        else if (r > target + visible - 1) target = r - visible + 1;
        sScroll.target = Math.max(0, Math.min(rows - visible, target));
        if (snap) sScroll.snap(sScroll.target);
        searchDirty = true;
        spoken.focusMoved();
    }

    /** Recs has new results (or a result's details or picture): the grid follows; after a voice search, the focus too. */
    private void updateResults() {
        if (!sheetIsSearch) return;
        List<Recs.Pick> list = recs.results();
        if (!samePicks(list, results) || resultFocus.length != list.size()) {
            boolean grew = list.size() > results.size() && samePicks(list.subList(0, results.size()), results);   // more rows under the same ones: the focused card stays as it is
            Spring[] focus = new Spring[list.size()];
            for (int i = 0; i < focus.length; i++) focus[i] = grew && i < resultFocus.length ? resultFocus[i] : new Spring(0.3f, 0.82f, 0);
            resultFocus = focus;
            resultLabels = resultMetas = null;
            if (sIndex >= list.size()) sIndex = Math.max(0, list.size() - 1);
            if (sZone == S_RESULTS && list.isEmpty()) sZone = S_FIELD;
        } else {
            resultMetas = null;   // details came in
        }
        results = list;
        if (jumpToResults && !results.isEmpty() && !suggesting() && searchOpen) {
            jumpToResults = false;
            sZone = S_RESULTS;
            sIndex = 0;
            announceForAccessibility(Ui.plural("plural|one:{n} result|other:{n} results", results.size()));
        }
        retargetSearch(false);
    }

    /** The result's card rectangle (in `out`), as drawn at rest with the grid scrolled where it is heading. */
    private RectF resultRect(int i, RectF out) {
        float gridWidth = S_COLS * S_W + (S_COLS - 1) * S_GAP;
        float x = ((1920 - gridWidth) / 2 + (i % S_COLS) * (S_W + S_GAP)) * k;
        float y = (gridTop() + (i / S_COLS - sScroll.target) * S_ROW) * k;
        out.set(x, y, x + S_W * k, y + S_H * k);
        return out;
    }

    /** Keys on the page: arrows among the field, the mic and the results; OK types, listens or opens; Back closes. */
    private boolean searchKey(KeyEvent e, boolean down) {
        if (listening && down && e.getKeyCode() == KeyEvent.KEYCODE_BACK) {   // Back while listening: stop, stay on the page
            stopListening();
            return true;
        }
        int code = e.getKeyCode();
        if (down && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            holdArmed = false;
            handler.removeCallbacks(holdStart);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) moveSearch(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0,
                        code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okDown = true;
                        okHeld = false;
                        handler.removeCallbacks(holdStart);
                        holdArmed = canRateResult();
                        if (holdArmed) handler.postDelayed(holdStart, HOLD_MS);
                    } else if (okDown && holdArmed && e.isLongPress()) {
                        hold();
                    }
                } else {
                    holdArmed = false;
                    handler.removeCallbacks(holdStart);
                    if (okDown && !okHeld && !e.isCanceled() && spoken.keyClick()) searchActivate();
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) {
                        if (nameBack.isEmpty()) closeSearch(); else searchGoBack();   // the search came from a name on a page
                        click.move();
                    }
                    backDown = false;
                }
                return true;
            default:
                return false;   // letters from a keyboard go on to the field
        }
    }

    private void moveSearch(int dx, int dy) {
        if (listening) stopListening();   // moving on: the microphone is let go at once (the user's ask)
        int n = results.size();
        int zone = sZone, index = sIndex;
        if (sZone == S_RESULTS) {
            int r = sIndex / S_COLS, col = sIndex % S_COLS, rows = (n + S_COLS - 1) / S_COLS;
            if (dx != 0) {
                int first = r * S_COLS, last = Math.min(n, first + S_COLS) - 1;   // along the row, wrapping at its ends
                index = first + wrap(sIndex - first, dx, last - first + 1);
            } else if (dy < 0 && r == 0 && showRecents()) {
                zone = S_RECENT;
                index = 0;
            } else if (dy < 0 && r == 0) {
                zone = col == 0 ? S_KIND : col == 1 ? S_LANG : S_GENRE;   // the drop-downs sit over the grid's left
            } else {
                int targetRow = r + dy;
                if (targetRow >= 0 && targetRow < rows) index = Math.min(n - 1, targetRow * S_COLS + col);
            }
        } else if (sZone == S_KIND || sZone == S_LANG || sZone == S_GENRE) {   // the drop-downs' row, under the field
            if (dy < 0) zone = S_FIELD;
            else if (dy > 0 && showRecents()) {
                zone = S_RECENT;
                index = 0;
            } else if (dy > 0 && n > 0) {
                zone = S_RESULTS;
                index = sZone == S_KIND ? 0 : Math.min(n - 1, sZone == S_LANG ? 1 : 2);
            } else if (dx != 0) zone = S_PILLS[wrap(sZone == S_KIND ? 0 : sZone == S_LANG ? 1 : 2, dx, S_PILLS.length)];
        } else if (sZone == S_RECENT) {   // the recent searches' line
            if (dy < 0) zone = S_KIND;
            else if (dy > 0 && n > 0) {
                zone = S_RESULTS;
                index = 0;
            } else if (dx != 0) index = Math.max(0, Math.min(recents.size() - 1, sIndex + dx));
        } else if (dy > 0) {
            zone = S_KIND;
        } else if (dx != 0) {   // the field, the mic, then Clear while there is something to clear: a row that wraps
            int[] row = canClear() ? new int[] {S_FIELD, S_MIC, S_CLEAR} : new int[] {S_FIELD, S_MIC};
            int at = 0;
            while (at < row.length - 1 && row[at] != sZone) at++;
            zone = row[wrap(at, dx, row.length)];
        }
        if (zone == S_RESULTS && index / S_COLS >= (n - 1) / S_COLS) recs.searchMore();   // the last row: the next ones, if there are more
        if (zone == sZone && index == sIndex) return;
        sZone = zone;
        sIndex = index;
        retargetSearch(false);
        click.move();
    }

    /** "" (all), then the languages this home watches. */
    private static String[] searchLanguages() {
        List<String> out = new ArrayList<>(Tabs.languages());
        out.add(0, "");
        return out.toArray(new String[0]);
    }

    /** A filter changed: the pills take their new names and the words are looked up again with it. */
    private void searchFiltered() {
        layoutSearchPills();
        recs.search(field.getText().toString());
        searchDirty = true;
        wake();
    }

    private String kindLabel() {
        return recs.searchKind.isEmpty() ? Ui.tr("Movies · Series") : menuLabel("kind:" + recs.searchKind);
    }

    private static final int[] S_PILLS = {S_KIND, S_LANG, S_GENRE};   // the drop-downs, left to right

    /** "All genres", "Comedy", then "Comedy +2". */
    private String searchGenreLabel() {
        String[] on = recs.searchGenres.split(",");
        return on.length == 1 ? menuLabel("genre:" + on[0]) : menuLabel("genre:" + on[0]) + " +" + (on.length - 1);
    }

    private String langLabel() {
        return recs.searchLang.isEmpty() ? Ui.tr("All languages") : Ui.contentLanguage(recs.searchLang);
    }

    /** Something to clear: words in the field or results under it. */
    private boolean canClear() {
        return field.getText().length() > 0 || (!results.isEmpty() && !suggesting());
    }

    /** Clear: the words and the results go (no deleting letter by letter), the focus lands on the field; the mic listens again on OK. */
    private void clearSearch() {
        hideKeyboard();
        if (listening) stopListening();
        handler.removeCallbacks(runSearch);
        field.setText("");
        handler.removeCallbacks(runSearch);   // the watcher queued one
        recs.search("");
        sZone = S_FIELD;
        sIndex = 0;
        retargetSearch(false);
        click.move();
        announceForAccessibility(Ui.tr("Search for a film or a show"));
        searchDirty = true;
        wake();
    }

    private boolean canRateResult() {
        return searchOpen && sZone == S_RESULTS && sIndex < results.size() && results.get(sIndex).detailed;
    }

    /** OK on the page: the field opens the keyboard, the mic listens, a result opens the title's page. */
    private void searchActivate() {
        if (listening && sZone != S_MIC) stopListening();   // OK on something else: no late words over what it opens
        if (sZone == S_FIELD) {
            showKeyboard();
            return;
        }
        if (sZone == S_MIC) {
            startVoice();
            return;
        }
        if (sZone == S_CLEAR) {
            clearSearch();
            return;
        }
        if (sZone == S_RECENT) {   // that search again
            if (sIndex < recents.size()) searchFor(recents.get(sIndex));
            return;
        }
        if (sZone == S_KIND) {   // a switch, not a list: Movies, Series, both, and round again
            click.open();
            recs.setSearchKind(recs.searchKind.equals("movie") ? "tv" : recs.searchKind.equals("tv") ? "" : "movie");
            List<String> kept = new ArrayList<>();   // series have no Horror or Romance on TMDB: those go with Movies
            for (String g : Genres.offered(recs.searchKind)) if (("," + recs.searchGenres + ",").contains("," + g + ",")) kept.add(g);
            recs.searchGenres = TextUtils.join(",", kept);
            searchFiltered();
            announceForAccessibility(kindLabel());
            return;
        }
        if (sZone == S_LANG || sZone == S_GENRE) {   // its drop-down: one language, or genres each on or off
            hideKeyboard();
            menuPick = null;
            menuPills = sZone == S_LANG ? SEARCH_LANG : SEARCH_GENRE;
            menuActions.clear();
            if (sZone == S_LANG) {
                java.util.Collections.addAll(menuActions, searchLanguages());
            } else {
                menuActions.add("genre:");
                for (String g : Genres.offered(recs.searchKind)) menuActions.add("genre:" + g);
            }
            openMenu(null, sZone == S_LANG ? langRect : genreRect);
            menuIndex = Math.max(0, menuActions.indexOf(chosen().split(",")[0]));
            aim(menuFocus, menuIndex, true);
            return;
        }
        if (sIndex >= results.size()) return;
        Recs.Pick p = results.get(sIndex);
        if (!p.detailed) return;   // its app isn't known yet
        recs.rememberSearch(field.getText().toString());   // a search you meant: among the recent ones
        layoutSearchPills();
        openInfo(p);   // its page: you pick where to watch it (Stremio included), even with one app
    }

    /**
     * Google's Speech Recognition and Synthesis first (it listens as soon as it opens), then Google TV's own voice input
     * (the Assistant app's: it only listens once the remote's Assistant button is pressed, so pressing OK on the mic
     * and speaking gave nothing).
     */
    // MARK: - Voice (the Search page's mic): Android's speech recognizer in-app first (the TV's default service, Google's
    // Speech Services), "Listening…" in the field, no screen over the home. When it can't record (ERROR_AUDIO: on this
    // TCL the whole audio input path was dead until a restart, Google's own hotword included), Google's Speech Services
    // screen takes over (RECOGNIZERS); its answer comes back to activityResult. Google TV's own recognition service
    // (katniss) is never bound: it loops on AudioRecord -38 here and never answers.

    private static final int REQ_MIC = 42, REQ_VOICE = 41;
    /**
     * Google's Speech Services screen first: it is the one that hears the remote's microphone here (verified by the user).
     * Google TV's own voice input (katniss) records from the TV's mics, which this TCL has none of: it fails, silently.
     */
    private static final String[] RECOGNIZERS = {"com.google.android.tts", "com.google.android.katniss"};
    private android.speech.SpeechRecognizer speech;
    private boolean listening;
    private volatile Boolean voiceAvailable;   // null until the start-up check answers
    private static final long VOICE_AFTER_MS = 320;   // the Search page is open by then: a slow speech service can't stall the press
    /** Which recognition service `speech` binds: only the TV's default (Settings: voice_recognition_service). */
    private int speechService;
    private static final android.content.ComponentName[] SPEECH_SERVICES = {null};
    private String heardSoFar = "";

    private void startVoice() {
        hideKeyboard();
        if (listening) {
            stopListening();
            return;
        }
        Context ctx = getContext();
        long t0 = SystemClock.uptimeMillis();
        Boolean known = voiceAvailable;
        boolean available = known != null ? known : android.speech.SpeechRecognizer.isRecognitionAvailable(ctx);
        slowVoice("recognition available?", t0);
        if (!available) {
            startVoiceIntent();
            return;
        }
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        speechService = 0;
        listen();
    }

    /** HomeActivity: the microphone permission's answer. */
    void permissionResult(int request, boolean granted) {
        if (request != REQ_MIC) return;
        if (granted) listen();
        else noVoice(Ui.tr("Without the microphone permission, type the name instead."));
    }

    /** Voice can't be had: says why, and the keyboard takes over, the page staying open. */
    private void noVoice(String why) {
        listening = false;
        searchDirty = true;
        showToast(why, NOTE_ERROR);
        if (searchOpen) {
            sZone = S_FIELD;
            retargetSearch(false);
            showKeyboard();
        }
        wake();
    }

    /** shortcut: logs which voice call blocks the screen (1.3 s once, 2026-12-21); drop once known. */
    private static void slowVoice(String what, long since) {
        long ms = SystemClock.uptimeMillis() - since;
        if (ms > 100) AppLog.w("voice: " + what + " " + ms + " ms on the main thread");
    }

    private void listen() {
        long t0 = SystemClock.uptimeMillis();
        if (speech == null) {
            android.content.ComponentName service = SPEECH_SERVICES[speechService];
            speech = service == null ? android.speech.SpeechRecognizer.createSpeechRecognizer(getContext())
                    : android.speech.SpeechRecognizer.createSpeechRecognizer(getContext(), service);
            speech.setRecognitionListener(new android.speech.RecognitionListener() {
                @Override public void onReadyForSpeech(android.os.Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, android.os.Bundle params) {}

                @Override public void onPartialResults(android.os.Bundle b) {
                    java.util.ArrayList<String> words = b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                    if (words == null || words.isEmpty() || words.get(0).trim().isEmpty()) return;
                    heardSoFar = words.get(0).trim();
                    searchDirty = true;
                    wake();
                }

                @Override public void onResults(android.os.Bundle b) {
                    if (!listening) return;   // cancelled (Back, Clear): a late answer changes nothing
                    listening = false;
                    searchDirty = true;
                    java.util.ArrayList<String> words = b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                    String q = words == null || words.isEmpty() ? heardSoFar : words.get(0).trim();
                    if (q.isEmpty()) showToast(Ui.tr("Didn't catch that. Try again."), NOTE_ERROR);
                    else heard(q);
                    wake();
                }

                @Override public void onError(int code) {
                    if (!listening) return;   // cancelled (Back, Clear): the recognizer's error for that is no reason for Google's screen
                    listening = false;
                    searchDirty = true;
                    wake();
                    switch (code) {
                        case android.speech.SpeechRecognizer.ERROR_NO_MATCH:
                        case android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                            if (!heardSoFar.isEmpty()) heard(heardSoFar);   // the final answer never came, but words did
                            else showToast(Ui.tr("Didn't catch that. Try again."), NOTE_ERROR);
                            return;
                        case android.speech.SpeechRecognizer.ERROR_NETWORK:
                        case android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                            showToast(Ui.tr("Voice search needs the internet. Type the name instead."), NOTE_ERROR);
                            return;
                        default:   // the service can't record (3: the TV's microphone is off for apps) or is broken
                            if (speechService + 1 < SPEECH_SERVICES.length) {   // the next service: the Assistant's own may do better
                                AppLog.w("voice: recognizer error " + code + " from service " + speechService + "; trying the next");
                                speech.destroy();
                                speech = null;
                                speechService++;
                                listen();
                                return;
                            }
                            AppLog.w("voice: recognizer error " + code + ": no service can hear the TV's microphone; Google TV's voice input instead");
                            speech.destroy();
                            speech = null;
                            startVoiceIntent();
                    }
                }
            });
        }
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getContext().getPackageName())
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        listening = true;
        heardSoFar = "";
        searchDirty = true;
        click.open();
        announceForAccessibility(Ui.tr("Listening…"));
        wake();
        try {
            slowVoice("create", t0);
            long t1 = SystemClock.uptimeMillis();
            speech.startListening(intent);
            slowVoice("startListening", t1);
        } catch (RuntimeException e) {
            AppLog.w("voice: " + e.getMessage() + "; Google TV's voice input instead");
            startVoiceIntent();
        }
    }

    /**
     * Google TV's voice input over the home: it takes the remote's microphone when its button is pressed and answers
     * to activityResult. One recognizer, named: with two on the TV, Android asked which to use every time.
     */
    private void startVoiceIntent() {
        listening = false;
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, Ui.tr("Say the name of a film or a show"))
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        for (String pkg : RECOGNIZERS) {
            intent.setPackage(pkg);
            if (!getContext().getPackageManager().queryIntentActivities(intent, 0).isEmpty()) break;
            intent.setPackage(null);
        }
        try {
            activity.startActivityForResult(intent, REQ_VOICE);
            click.open();
        } catch (android.content.ActivityNotFoundException e) {
            noVoice(Ui.tr("This TV has no voice input: type the name instead."));
        }
    }

    /** HomeActivity: Google TV's voice input answered (or was dismissed). */
    void activityResult(int request, int result, Intent data) {
        if (request != REQ_VOICE) return;
        java.util.ArrayList<String> words = data == null ? null : data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (result != Activity.RESULT_OK || words == null || words.isEmpty() || words.get(0).trim().isEmpty()) {
            if (result != Activity.RESULT_CANCELED) showToast(Ui.tr("Didn't catch that. Try again."), NOTE_ERROR);
            return;
        }
        heard(words.get(0).trim());
    }

    // The remote's Assistant button opens Google's voice screen without a key (RemoteKeys.onWindow). RemoteKeyService
    // (another process) brings us back over it only while RemoteKeys.searchFlag exists: the Search page in view with
    // nothing of ours over it. Google's screen only pauses us (it is see-through), so the file outlives a pause, not a stop.
    private static final ExecutorService FLAG = Ui.background(1);   // the file is never touched on the UI thread
    private boolean searchFlagOn, inView;

    /** HomeActivity: started or stopped (another app covers the home screen whole). */
    void inView(boolean on) {
        inView = on;
        syncSearchFlag();
    }

    /** HomeActivity: the Assistant button was pressed on the Search page. Listens once Google's screen has let the microphone go. */
    void voiceKey() {
        handler.postDelayed(() -> { if (running && searchOpen && !infoOpen && !menuOpen && !listening) startVoice(); }, VOICE_AFTER_MS);
    }

    private void syncSearchFlag() {
        boolean on = inView && searchOpen && !infoOpen && !menuOpen;
        if (on == searchFlagOn) return;
        searchFlagOn = on;
        final java.io.File f = RemoteKeys.searchFlag(getContext());
        FLAG.execute(() -> {
            try {
                if (on) f.createNewFile(); else f.delete();
            } catch (java.io.IOException e) {
                AppLog.w("search flag: " + e);
            }
        });
    }

    private void stopListening() {
        if (speech != null) speech.cancel();
        listening = false;
        searchDirty = true;
        wake();
    }

    /** The field's grey line: what's being heard while listening, else the invitation. */
    private String fieldHint() {
        if (!listening) return Ui.tr("Search for a film or a show");
        return heardSoFar.isEmpty() ? Ui.tr("Listening…") : heardSoFar;
    }

    /** What was said: into the field, searched at once. */
    private void heard(String q) {
        AppLog.w("voice search: " + q);
        if (!searchOpen) openSearch(false);
        recs.rememberSearch(q);
        searchFor(q);
        layoutSearchPills();
    }

    /** The words into the field, searched at once; the focus goes to the results when they come. */
    private void searchFor(String q) {
        handler.removeCallbacks(runSearch);
        field.setText(q);
        field.setSelection(q.length());
        handler.removeCallbacks(runSearch);   // the watcher queued one: run it now instead
        recs.search(q);
        jumpToResults = true;
        searchDirty = true;
        wake();
    }

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        if (listening) stopListening();   // typing instead: a late "didn't catch that" from the microphone would be noise
        editing = true;
        field.requestFocus();
        imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        searchDirty = true;
        wake();
    }

    private void hideKeyboard() {
        if (!editing) return;
        editing = false;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(field.getWindowToken(), 0);
        requestFocus();
        searchDirty = true;
        wake();
    }

    /** What the keyboard typed, a moment after the last key (TMDB is asked once per pause, not per letter). */
    private void queryChanged() {
        handler.removeCallbacks(runSearch);
        handler.postDelayed(runSearch, 450);
        searchDirty = true;
        wake();
    }

    /** The TV's keyboard types here. Invisible (alpha 0): the page draws the text itself. Back closes the keyboard. */
    private final class Field extends EditText {
        Field(Context c) {
            super(c);
            setSingleLine(true);
            setInputType(EditorInfo.TYPE_CLASS_TEXT | EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
            setHint(Ui.tr("Search for a film or a show"));
            setAlpha(0f);
            setBackground(null);
            setCursorVisible(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);   // Spoken reads the drawn field
            addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { queryChanged(); }
                @Override public void afterTextChanged(Editable s) {}
            });
            setOnEditorActionListener((v, action, event) -> {
                hideKeyboard();
                handler.removeCallbacks(runSearch);
                recs.search(getText().toString());
                jumpToResults = true;
                return true;
            });
        }

        @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_BACK && editing) {
                if (event.getAction() == KeyEvent.ACTION_UP) hideKeyboard();
                return true;
            }
            return super.onKeyPreIme(keyCode, event);
        }
    }

    /** A drop-down on the Search page: a glass capsule with its choice and a chevron, white while focused or open; brighter text when it filters. */
    private void drawSearchPill(Canvas c, RectF rect, String label, float f, boolean on) {
        drawSearchPill(c, rect, label, f, on, true);
    }

    /** `dropDown`: a chevron after the text; otherwise a magnifier before it (a recent search). */
    private void drawSearchPill(Canvas c, RectF rect, String label, float f, boolean on, boolean dropDown) {
        float s = 1 + 0.04f * f, r = rect.height() / 2 * s;
        cell.set(rect.centerX() - rect.width() * s / 2, rect.centerY() - rect.height() * s / 2,
                rect.centerX() + rect.width() * s / 2, rect.centerY() + rect.height() * s / 2);
        tmp.set(cell);
        tmp.offset(0, (6 + 8 * f) * k);
        shadow.setColor(Ui.alpha(0xFF000000, 0.3f + 0.2f * f));
        shadows.draw(c, tmp, r, SHADOW_BLUR * k, shadow);
        scene.glass(c, cell, r, SMOKE, 0.55f, 0, 0, 0.02f, 1 - f);
        fill.setShader(null);
        if (on && f < 0.99f) {   // a filter at work: a lighter capsule, as a chosen pill
            fill.setColor(Ui.alpha(0xFFFFFFFF, 0.16f * (1 - f)));
            c.drawRoundRect(cell, r, r, fill);
        }
        if (f > 0.01f) {
            fill.setColor(Ui.alpha(0xFFFFFFFF, f));
            c.drawRoundRect(cell, r, r, fill);
        }
        int ink = blend(on ? 0xFFFFFFFF : 0xBFFFFFFF, L_INK, f);
        sPill.setColor(ink);
        float x = cell.left + 26 * k, cy = cell.centerY();
        if (!dropDown) {
            float sw = Symbols.width(getContext(), "search", 22 * k);
            Symbols.draw(getContext(), c, "search", x + sw / 2, cy, 22 * k, ink);
            x += sw + 12 * k;
            fitPaint.set(sPill);
            c.drawText(TextUtils.ellipsize(label, fitPaint, cell.right - 26 * k - x, TextUtils.TruncateAt.END).toString(), x, cy + Ui.halfCap(sPill), sPill);
            return;
        }
        c.drawText(label, x, cy + Ui.halfCap(sPill), sPill);
        float cx = x + sPill.measureText(label) + 20 * k, d = 6 * k;
        if (rect == kindRect) {   // a switch (OK steps through its choices), not a list
            Symbols.draw(getContext(), c, "swap", cx, cy, 22 * k, ink);
            return;
        }
        // The chevron: two strokes, the way down.
        fill.setColor(ink);
        fill.setStrokeWidth(3 * k);
        fill.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx - d, cy - d / 2, cx, cy + d / 2, fill);
        c.drawLine(cx, cy + d / 2, cx + d, cy - d / 2, fill);
        fill.setStrokeWidth(0);
    }

    /** The page: the field (the query, or a hint), the mic, a line on how the search is going, the results. */
    private void drawSearch(Canvas c) {
        c.drawColor(0xA8000000);
        float shift = sScroll.value * S_ROW * k;
        // The field: a smoked glass capsule, white while focused (the tvOS focus), the magnifier at its left end.
        float f = Ui.clamp(fieldFocus.value), r = fieldRect.height() / 2 + 3 * k * f;
        cell.set(fieldRect);
        cell.inset(-3 * k * f, -3 * k * f);   // a few px all around: 2 % of its width was 16 px a side, up to the mic
        tmp.set(cell);
        tmp.offset(0, (6 + 8 * f) * k);
        shadow.setColor(Ui.alpha(0xFF000000, 0.3f + 0.2f * f));
        shadows.draw(c, tmp, r, SHADOW_BLUR * k, shadow);
        scene.glass(c, cell, r, SMOKE, 0.55f, 0, 0, 0.02f, 1 - f);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(0xFFFFFFFF, f));
            c.drawRoundRect(cell, r, r, fill);
        }
        float pad = 30 * k, icon = 27 * k, iconW = Symbols.width(getContext(), "search", icon);
        int ink = blend(0xEBFFFFFF, L_INK, f);
        Symbols.draw(getContext(), c, "search", cell.left + pad + iconW / 2, cell.centerY(), icon, editing ? ink : blend(0x99FFFFFF, L_DIM, f));
        String query = field.getText().toString();
        float textX = cell.left + pad + iconW + 20 * k, textRight = cell.right - pad;
        if (query.isEmpty()) {
            sHint.setColor(blend(0x80FFFFFF, L_DIM, f));
            c.drawText(fieldHint(), textX, cell.centerY() + Ui.halfCap(sHint), sHint);
        } else {
            sQuery.setColor(ink);
            fitPaint.set(sQuery);
            String shown = TextUtils.ellipsize(query, fitPaint, textRight - textX - 6 * k, TextUtils.TruncateAt.START).toString();
            c.drawText(shown, textX, cell.centerY() + Ui.halfCap(sQuery), sQuery);
            if (editing) {   // the caret, where the keyboard will add letters
                float cx = textX + sQuery.measureText(shown) + 3 * k;
                fill.setShader(null);
                fill.setColor(ink);
                c.drawRect(cx, cell.centerY() - 18 * k, cx + 2.5f * k, cell.centerY() + 18 * k, fill);
            }
        }
        drawRoundButton(c, "mic", listening ? Ui.tr("Listening…") : Ui.tr("Search by voice"), micRect, Ui.clamp(Math.max(micFocus.value, listening ? 1 : 0)), Ui.clamp(micFocus.value), 27 * k, false);
        if (canClear()) drawRoundButton(c, "close", Ui.tr("Clear the search"), clearRect, Ui.clamp(clearFocus.value), 25 * k);
        boolean open = menuOpen && (menuPills == SEARCH_LANG || menuPills == SEARCH_GENRE);   // its pill stays white under its drop-down
        drawSearchPill(c, kindRect, kindLabel(), Ui.clamp(kindFocus.value), !recs.searchKind.isEmpty());
        drawSearchPill(c, langRect, langLabel(), Math.max(Ui.clamp(langFocus.value), open && menuPills == SEARCH_LANG ? 1 : 0), !recs.searchLang.isEmpty());
        drawSearchPill(c, genreRect, searchGenreLabel(), Math.max(Ui.clamp(genreFocus.value), open && menuPills == SEARCH_GENRE ? 1 : 0), !recs.searchGenres.isEmpty());
        // How it is going, under the field.
        String status = null;
        if (recs.searching()) status = Ui.tr("Searching…");
        else if (!recs.searchError().isEmpty()) status = Ui.trf("Couldn't search now: {error}", "error", recs.searchError());
        else if (results.isEmpty() && !recs.searchQuery().isEmpty() && recs.searchQuery().equals(query.trim())) status = Ui.trf("Nothing found for “{query}”", "query", query.trim());
        else if (query.trim().isEmpty()) status = Ui.tr("Type the name, or press the mic and say it.");
        if (status == null && !results.isEmpty() && !suggesting() && recs.searchWide()) status = Ui.tr("Nothing with your filters. These are the results without them.");
        if (status == null && !results.isEmpty() && !suggesting() && !recs.searchMeant().isEmpty()) status = Ui.trf("Showing results for “{query}”", "query", recs.searchMeant());
        if (status == null && !results.isEmpty() && !suggesting()) status = Ui.plural("plural|one:{n} result|other:{n} results", results.size());
        if (status != null) {   // over the grid's left edge, under the drop-downs
            fitPaint.set(gridLabel);
            fitPaint.setTextAlign(Paint.Align.LEFT);
            c.drawText(status, (1920 - (S_COLS * S_W + (S_COLS - 1) * S_GAP)) / 2 * k, (S_GRID_TOP - 52) * k, fitPaint);   // clear of a focused card in the first row: it grows 8 px, rises 12 and its ring adds 9
        }
        if (suggesting()) {
            fitPaint.set(gridLabel);
            fitPaint.setTextAlign(Paint.Align.LEFT);
            c.drawText(Ui.tr("Popular now"), fieldRect.left, (gridTop() - 52) * k, fitPaint);
        }
        if (showRecents()) {   // the recent searches, under their heading
            fitPaint.set(gridLabel);
            fitPaint.setTextAlign(Paint.Align.LEFT);
            c.drawText(Ui.tr("Recent searches"), fieldRect.left, (S_GRID_TOP + 6) * k, fitPaint);
            for (int i = 0; i < recents.size(); i++) drawSearchPill(c, recentRects[i], recents.get(i), Ui.clamp(recentFocus[i].value), false, false);
        }
        // The results: poster cards, the title and its details under each.
        int n = results.size();
        if (resultLabels == null || resultLabels.length != n) resultLabels = new String[n];
        if (resultMetas == null || resultMetas.length != n) resultMetas = new String[n];
        // The grid in full once the focus is down among the results; dimmer while it is on the field or the mic.
        sRunning = false;
        int gridLayer = c.saveLayerAlpha(0, (gridTop() - 40) * k, w, h, Math.round(255 * Ui.clamp(resultsLit.value)));
        float gridWidth = S_COLS * S_W + (S_COLS - 1) * S_GAP, left = (1920 - gridWidth) / 2 * k, r0 = S_RADIUS * k;
        for (int i = 0; i < n; i++) {
            Recs.Pick p = results.get(i);
            int row = i / S_COLS, col = i % S_COLS;
            float x = left + col * (S_W + S_GAP) * k;
            float y = gridTop() * k + row * S_ROW * k - shift;
            if (y > h || y + S_ROW * k < 0) continue;
            gridCell.set(x, y, x + S_W * k, y + S_H * k);
            float rf = i < resultFocus.length ? Ui.clamp(resultFocus[i].value) : 0, rs = 1 + 0.07f * rf;
            Recs.Thumb t = recs.thumb(p, true);
            // The chosen card, as on the home screen: it grows and rises on a deeper shadow, with a thin bright rim
            // (nothing white laid over the picture).
            float cx = gridCell.centerX(), cy = gridCell.centerY() - 12 * k * rf;
            cell.set(cx - gridCell.width() * rs / 2, cy - gridCell.height() * rs / 2, cx + gridCell.width() * rs / 2, cy + gridCell.height() * rs / 2);
            float cr = r0 * rs;
            liftShadow(c, cell, cr, rf, 1, 1);
            if (t != null) {
                roundImageCover(c, t.bitmap, t.shader, cell, cr);
            } else {
                fill.setShader(null);
                fill.setColor(0xFF2C2C2E);
                c.drawRoundRect(cell, cr, cr, fill);
                if (p.title != null) {   // no picture: the title on the card
                    fitPaint.set(gridLabel);
                    fitPaint.setColor(0xCCFFFFFF);
                    c.drawText(TextUtils.ellipsize(p.title, fitPaint, cell.width() - 40 * k, TextUtils.TruncateAt.END).toString(), cell.centerX(), cell.centerY() + Ui.halfCap(fitPaint), fitPaint);
                }
            }
            border.setColor(0x14FFFFFF);
            c.drawRoundRect(cell, cr, cr, border);
            drawFocusRing(c, cell, cr, rf);
            if (t != null) drawBadges(c, p, rs, 0);
            if (t != null && Feedback.UP.equals(p.verdict)) drawVerdict(c, rs, p.upcoming() ? "bell" : "bookmark", GIVEN);
            if (resultLabels[i] == null) resultLabels[i] = TextUtils.ellipsize(p.title == null ? "" : p.title, sTitle, S_W * k, TextUtils.TruncateAt.END).toString();
            if (resultMetas[i] == null) resultMetas[i] = p.meta == null ? "" : TextUtils.ellipsize(p.meta, sMeta, S_W * k, TextUtils.TruncateAt.END).toString();
            sTitle.setColor(blend(0xD9FFFFFF, 0xFFFFFFFF, rf));
            sRunning |= drawName(c, p.title, resultLabels[i], gridCell.left, gridCell.bottom + 44 * k, gridCell.width(), sTitle, rf);
            if (!resultMetas[i].isEmpty()) {
                sMeta.setColor(blend(0x99FFFFFF, 0xE6FFFFFF, rf));
                c.drawText(resultMetas[i], gridCell.left, gridCell.bottom + 78 * k, sMeta);
            }
        }
        c.restoreToCount(gridLayer);
    }

    // MARK: - TalkBack: every reachable item as a virtual node (Spoken). Id = group * 1000 + index + 1.

    /** The drawer's weather (0) and quotes (1) cards: read by TalkBack, never focused by the remote. */
    private static final int GRID = 9, WIDGETS = 8;
    /** The Search page: 0 the field, 1 the mic, 2 + i the results. The info page: its row of buttons. */
    private static final int SEARCH = 7, INFO_ROW = 6;
    /** A series' list: its seasons, its episodes, and what the episode's panel offers. */
    private static final int EP_SEASONS = 12, EP_ROWS = 13, EP_ACTIONS = 14;

    private static int a11yId(int group, int index) {
        return group * 1000 + index + 1;
    }

    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
        return spoken;
    }

    private void a11yItems(List<Integer> out) {
        if (dlOpen) {
            for (int i = 0; i < dlItems.size(); i++) out.add(a11yId(DOWNLOAD_ROWS, i));
            return;
        }
        if (infoOpen && epOpen) {
            for (int i = 0; i < epActions.size(); i++) out.add(a11yId(EP_ACTIONS, i));
            return;
        }
        if (infoOpen && epIn) {
            if (epSeasons.size() > 1) for (int i = 0; i < epSeasonNames.length; i++) out.add(a11yId(EP_SEASONS, i));
            for (int i = 0; i < eps.size(); i++) out.add(a11yId(EP_ROWS, i));
            return;
        }
        if (infoOpen) {
            for (int i = 0; i < infoActions.size(); i++) out.add(a11yId(INFO_ROW, i));
            return;
        }
        if (searchOpen) {
            out.add(a11yId(SEARCH, 0));
            out.add(a11yId(SEARCH, 1));
            if (canClear()) out.add(a11yId(SEARCH, 2));
            out.add(a11yId(SEARCH, 900));
            out.add(a11yId(SEARCH, 901));
            out.add(a11yId(SEARCH, 902));
            if (showRecents()) for (int i = 0; i < recents.size(); i++) out.add(a11yId(SEARCH, 910 + i));
            for (int i = 0; i < results.size(); i++) out.add(a11yId(SEARCH, 3 + i));
            return;
        }
        if (sheetOpen) {
            for (int i = 0; i < others.size(); i++) out.add(a11yId(GRID, i));
            return;
        }
        if (picksOn()) out.add(a11yId(Z_TOP, SEARCH_SLOT));
        if (picksOn()) for (int i = 0; i < nTabs(); i++) out.add(a11yId(Z_TOP, i));
        for (int i = TABS; i < TABS + lightButtons.size(); i++) out.add(a11yId(Z_TOP, i));
        for (int i = 0; i < visible(); i++) out.add(a11yId(Z_CARDS, i));
        for (int i = shelfFirst; i < Math.min(shelf.size(), shelfFirst + shelfVisible); i++) out.add(a11yId(Z_SHELF, i));
        for (int i = 0; i < watchItems.size(); i++) out.add(a11yId(Z_WATCH, i));
        for (int i = 0; i < drawerItems.size(); i++) out.add(a11yId(Z_DRAWER, i));
        if (drawerOpen && DRAWER_WEATHER) out.add(a11yId(WIDGETS, 0));
        if (drawerOpen && Prefs.quotes() && HomeData.active().length > 0) out.add(a11yId(WIDGETS, 1));
    }

    private String a11yText(int id) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        switch (group) {
            case GRID:
                if (i >= others.size()) return "";
                return label(others, i) + ", " + Ui.trf("{i} of {n}", "i", i + 1, "n", others.size());
            case Z_TOP:
                if (i == SEARCH_SLOT) return Ui.tr("Search");
                if (i >= TABS) return label(lightButtons, i - TABS);
                if (i >= nTabs()) return "";
                return Ui.trf("{name}, tab {i} of {n}", "name", tabs()[i], "i", i + 1, "n", nTabs());
            case Z_CARDS: return i < visible() ? pickText(cards.get(cardAt(i))) : "";
            case INFO_ROW: return i < infoActions.size() ? infoLabel(i) : "";
            case EP_SEASONS: return i < epSeasonNames.length ? epSeasonNames[i] + ", " + epSeasonNotes[i] : "";
            case EP_ROWS: return i < eps.size() && i < epFull.length ? epFull[i] + ", " + epSubs[i] + (epSeen[i] ? ", " + Ui.tr("Watched") : i == epNext && eps.get(i).out() ? ", " + epNextTag : "") : "";
            case EP_ACTIONS: return i < epActions.size() ? epLabels.get(i) + (epNotes.get(i).isEmpty() ? "" : ", " + epNotes.get(i)) : "";
            case DOWNLOAD_ROWS: return i < dlItems.size() ? dlRowText(i) : "";
            case SEARCH:
                if (i == 0) return field.getText().length() == 0 ? Ui.tr("Search for a film or a show") : field.getText().toString();
                if (i == 1) return Ui.tr("Search by voice");
                if (i == 2) return Ui.tr("Clear the search");
                if (i == 900) return kindLabel();
                if (i == 901) return langLabel();
                if (i == 902) return searchGenreLabel();
                if (i >= 910) return i - 910 < recents.size() ? Ui.trf("Search again: {query}", "query", recents.get(i - 910)) : "";
                if (i - 3 >= results.size()) return "";
                Recs.Pick p = results.get(i - 3);
                return pickText(p) + (p.detailed && p.pkg == null ? ". " + Ui.tr("Not on your streaming apps.") : "");
            case Z_SHELF:
                if (reordering && i == shelfIndex) {
                    return Ui.trf("Moving {app}, position {n} of {total}",
                            "app", label(shelf, i), "n", i + 1, "total", shelf.size());
                }
                return label(shelf, i);
            case Z_DRAWER: return label(drawerItems, i);
            case Z_WATCH: {
                if (i >= watchItems.size()) return "";
                Watching.Entry e = watchItems.get(i);
                return Ui.tr("Continue Watching") + ". " + e.line1 + (e.line2 == null || e.line2.isEmpty() ? "" : ", " + e.line2);
            }
            case WIDGETS: return i == 0 ? weatherText() : quotesText();
            default: return "";
        }
    }

    /**
     * Where the item is now. Items off screen (the closed drawer, the sheet's hidden rows, the top while the drawer is
     * open) get a thin strip at that edge, so TalkBack's arrows can still reach them; going there brings them in.
     */
    private boolean a11yBounds(int id, Rect out) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        float dy;
        switch (group) {
            case GRID: {
                if (!sheetOpen || i >= others.size()) return false;
                float gridWidth = COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP;
                float x = ((1920 - gridWidth) / 2 + (i % COLUMNS) * (GRID_W + GRID_GAP)) * k;
                float y = (GRID_TOP + (i / COLUMNS - scroll.target) * GRID_ROW) * k;
                a11yRect.set(x, y, x + GRID_W * k, y + GRID_H * k);
                dy = 0;
                break;
            }
            case Z_TOP:
                if (i != SEARCH_SLOT && (i >= TABS + lightButtons.size() || (i >= nTabs() && i < TABS) || topRects[i].isEmpty())) return false;
                a11yRect.set(topRects[i]);
                dy = (i < TABS || i == SEARCH_SLOT ? heroLayer : status).getTranslationY();
                break;
            case DOWNLOAD_ROWS: {
                if (!dlOpen || i >= dlItems.size()) return false;
                dlRowRect(i, dlScroll.target, a11yRect);
                if (a11yRect.bottom <= 270 * k || a11yRect.top >= 1010 * k) return false;
                dy = 0;
                break;
            }
            case EP_SEASONS:
                if (!infoOpen || !epIn || i >= epSeasonNames.length) return false;
                a11yRect.set(MARGIN * k, seasonTop(i), (EL_X - 70) * k, seasonTop(i) + ES_H * k);
                dy = 0;
                break;
            case EP_ROWS: {
                if (!infoOpen || !epIn || i >= eps.size()) return false;
                float y = (EL_TOP + (i - epSlide.target) * EL_STEP) * k;
                a11yRect.set(EL_X * k, y, w - MARGIN * k, y + E_H * k);
                dy = 0;
                break;
            }
            case EP_ACTIONS: {
                if (!infoOpen || !epOpen || i >= epActions.size()) return false;
                float y = epBtnTop + i * E_BTN_STEP * k;
                a11yRect.set(w - (EP_W - 60) * k, y, w - 60 * k, y + E_BTN * k);
                dy = 0;
                break;
            }
            case INFO_ROW:
                if (!infoOpen || i >= infoActions.size()) return false;
                a11yRect.set(infoRects[i]);
                dy = 0;
                break;
            case SEARCH:
                if (!searchOpen) return false;
                if (i == 0) a11yRect.set(fieldRect);
                else if (i == 1) a11yRect.set(micRect);
                else if (i == 2) a11yRect.set(clearRect);
                else if (i == 900) a11yRect.set(kindRect);
                else if (i == 901) a11yRect.set(langRect);
                else if (i == 902) a11yRect.set(genreRect);
                else if (i >= 910 && i - 910 < recents.size()) a11yRect.set(recentRects[i - 910]);
                else if (i >= 900) return false;
                else if (i - 3 < results.size()) a11yRect.set(resultRect(i - 3, resultCell));
                else return false;
                dy = 0;
                break;
            case Z_CARDS:
                if (i >= visible()) return false;
                a11yRect.set(cardRects[i]);
                dy = heroLayer.getTranslationY();
                break;
            case Z_SHELF:
                if (i >= tileRects.length) return false;
                a11yRect.set(tileRects[i]);
                dy = tiles.getTranslationY();
                break;
            case Z_DRAWER:
                if (i >= drawerRects.length) return false;
                a11yRect.set(drawerRects[i]);
                dy = drawerOpen ? 0 : h;
                break;
            case Z_WATCH:
                if (i >= watchRects.length) return false;
                a11yRect.set(watchRects[i]);
                a11yRect.offset(watchScroll.value, 0);
                dy = watchLayer.getTranslationY();
                break;
            case WIDGETS:
                if (!drawerOpen) return false;
                a11yRect.set(i == 0 ? weatherCard : quotesCard);
                dy = 0;
                break;
            default:
                return false;
        }
        a11yRect.offset(0, dy);
        float edge = 24 * k;
        if (a11yRect.top >= h - edge) a11yRect.set(a11yRect.left, h - edge, a11yRect.right, h);
        else if (a11yRect.bottom <= edge) a11yRect.set(a11yRect.left, 0, a11yRect.right, edge);
        a11yRect.round(out);
        return out.width() > 0 && out.height() > 0;
    }

    private int a11yFocused() {
        if (dlOpen) return dlItems.isEmpty() ? -1 : a11yId(DOWNLOAD_ROWS, dlIndex);
        if (infoOpen && epOpen) return epActions.isEmpty() ? -1 : a11yId(EP_ACTIONS, epAct);
        if (infoOpen && epIn) return epOnChip ? a11yId(EP_SEASONS, epSeasonAt) : eps.isEmpty() ? -1 : a11yId(EP_ROWS, epIndex);
        if (infoOpen) return infoActions.isEmpty() ? -1 : a11yId(INFO_ROW, infoIndex);
        if (searchOpen) return a11yId(SEARCH, sZone == S_RESULTS ? 3 + sIndex : sZone == S_CLEAR ? 2 : sZone == S_KIND ? 900 : sZone == S_LANG ? 901 : sZone == S_GENRE ? 902 : sZone == S_RECENT ? 910 + sIndex : sZone);
        if (sheetOpen) return others.isEmpty() ? -1 : a11yId(GRID, gridIndex);
        switch (zone) {
            case Z_TOP: return a11yId(Z_TOP, topIndex);
            case Z_CARDS: return cardIndex < cards.size() ? a11yId(Z_CARDS, slotOf(cardIndex)) : -1;
            case Z_SHELF: return shelf.isEmpty() ? -1 : a11yId(Z_SHELF, shelfIndex);
            case Z_DRAWER: return drawerItems.isEmpty() ? -1 : a11yId(Z_DRAWER, drawerIndex);
            case Z_WATCH: return watchItems.isEmpty() ? -1 : a11yId(Z_WATCH, watchIndex);
            case WIDGETS: return a11yId(WIDGETS, widgetIndex);
            default: return -1;
        }
    }

    /** The drawer's widgets that are on (0 weather, 1 quotes), with the drawer open. */
    private List<Integer> widgets() {
        List<Integer> out = new ArrayList<>();
        if (!drawerOpen) return out;
        if (DRAWER_WEATHER) out.add(0);
        if (Prefs.quotes() && HomeData.active().length > 0) out.add(1);
        return out;
    }

    /** A spoken-feedback service (TalkBack) is on. */
    private boolean talkBack() {
        AccessibilityManager am = (AccessibilityManager) getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        return am != null && am.isEnabled()
                && !am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isEmpty();
    }

    /** TalkBack moved to an item: the remote's focus goes there (opening or closing the drawer on the way). */
    private void a11yFocus(int id) {
        wake();
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (group == DOWNLOAD_ROWS) {
            if (dlOpen && !dlSending && i < dlItems.size()) {
                dlIndex = i;
                dlFocus.target = i;
                dlScrollTo();
                click.move();
            }
            return;
        }
        if (group == EP_SEASONS || group == EP_ROWS || group == EP_ACTIONS) {
            if (!infoOpen || !epIn || epOpen != (group == EP_ACTIONS)) return;
            if (group == EP_ACTIONS) {
                if (i >= epActions.size()) return;
                epAct = i;
                aim(epActFocus, epAct, false);
            } else {
                if (i >= (group == EP_SEASONS ? epSeasons : eps).size()) return;
                epOnChip = group == EP_SEASONS;
                if (epOnChip) epSeasonAt = i; else epIndex = i;
                aimEp(false);
                if (epOnChip) showSeason();
            }
            click.move();
            epLayer.invalidate();
            spoken.focusMoved();   // the list slid: the other rows' places changed
            return;
        }
        if (group == INFO_ROW) {
            if (!infoOpen || i >= infoActions.size()) return;
            if (epOpen) closeEpisode();
            if (epIn) leaveEp();
            if (relRow >= 0) leaveRel();
            if (infoName >= 0) focusName(-1);
            infoIndex = i;
            aim(infoFocus, infoIndex, false);
            click.move();
            return;
        }
        if (infoOpen) return;
        if (group == SEARCH) {
            if (!searchOpen || (i >= 3 && i < 900 && i - 3 >= results.size())) return;
            sZone = i >= 910 ? S_RECENT : i == 900 ? S_KIND : i == 901 ? S_LANG : i == 902 ? S_GENRE : i >= 3 ? S_RESULTS : i == 2 ? S_CLEAR : i;
            if (i >= 910) sIndex = i - 910;
            else if (i >= 3 && i < 900) sIndex = i - 3;
            retargetSearch(false);
            click.move();
            return;
        }
        if (group == GRID) {
            if (!sheetOpen || i >= others.size()) return;
            gridIndex = i;
            retargetGrid(false);
            gridDirty = true;
            click.move();
            return;
        }
        if (covered() || reordering) return;
        switch (group) {
            case Z_DRAWER:
                if (i >= drawerItems.size()) return;
                if (!drawerOpen) openDrawer();
                drawerIndex = i;
                break;
            case WIDGETS:
                if (!widgets().contains(i)) return;
                widgetIndex = i;
                break;
            case Z_TOP:
                if (i == SEARCH_SLOT ? !picksOn() : i >= TABS + lightButtons.size() || (i < TABS && (!picksOn() || i >= nTabs()))) return;
                if (drawerOpen) closeDrawer();
                topIndex = i;
                if (i < TABS) selectTab(i);
                break;
            case Z_CARDS:
                if (i >= visible()) return;
                if (drawerOpen) closeDrawer();
                cardIndex = cardAt(i);
                break;
            case Z_SHELF:
                if (i >= shelf.size()) return;
                if (drawerOpen) closeDrawer();
                if (peekOpen) closeWatch();
                shelfIndex = i;
                break;
            case Z_WATCH:
                if (i >= watchItems.size()) return;
                if (drawerOpen) closeDrawer();
                if (!peekOpen) openWatch();
                watchIndex = i;
                break;
            default:
                return;
        }
        zone = group;
        retarget(false);
        click.move();
    }

    private static String label(List<HomeApps.Item> list, int i) {
        return i >= 0 && i < list.size() && list.get(i).label != null ? list.get(i).label : "";
    }

    /** A recommendation: title, details and the app that plays it. */
    private static String pickText(Recs.Pick p) {
        if (p == null) return "";
        StringBuilder s = new StringBuilder(p.title == null ? "" : p.title);
        if (!metaOf(p).isEmpty()) s.append(", ").append(metaOf(p));
        String app = Recs.serviceName(p);
        if (app != null && !app.isEmpty()) s.append(". App: ").append(app);
        return s.toString();
    }

    /** The weather card as TalkBack reads it: what it shows, in the same words and units. */
    private String weatherText() {
        StringBuilder s = new StringBuilder(Prefs.city().isEmpty() ? Ui.tr("Weather") : Prefs.city());
        HomeData.Weather wx = data.weather;
        if (Double.isNaN(wx.temp)) return s.append(". ").append(Ui.tr("No weather data right now.")).toString();
        s.append(". ").append(HomeData.degrees(wx.temp)).append(", ").append(HomeData.condition(wx.code, wx.isDay)).append(". ")
                .append(Ui.trf("High {max}, low {min}.", "max", HomeData.degrees(wx.max), "min", HomeData.degrees(wx.min)));
        int hours = Math.min(6, wx.hours.size());
        if (hours > 0) {
            StringBuilder list = new StringBuilder();
            for (int i = 0; i < hours; i++) {
                if (i > 0) list.append(", ");
                list.append(HomeData.hour(wx.hours.get(i))).append(' ').append(HomeData.degrees(wx.hourTemp.get(i)));
            }
            s.append(' ').append(Ui.trf("Next hours: {list}.", "list", list));
        }
        if (wx.sunrise != 0) s.append(' ').append(Ui.trf("talkback|Sunrise {time}", "time", Ui.time(wx.sunrise))).append('.');
        if (wx.sunset != 0) s.append(' ').append(Ui.trf("Sunset {time}", "time", Ui.time(wx.sunset))).append('.');
        return s.toString();
    }

    /** The quotes card as TalkBack reads it: each coin with its price and 24 h change. */
    private String quotesText() {
        StringBuilder s = new StringBuilder(Ui.tr("Crypto"));
        String stale = HomeData.staleness(data.pricesAt, 5 * 60_000L);
        s.append(", ").append(stale.isEmpty() ? Ui.tr("24h change") : Ui.trf("quotes|{ago}", "ago", stale)).append('.');
        for (int i : HomeData.active()) {
            s.append(' ').append(HomeData.coinName(i)).append(' ').append(HomeData.brl(data.prices[i]));
            if (!Double.isNaN(data.changes[i])) s.append(", ").append(HomeData.change(data.changes[i]));
            s.append('.');
        }
        return s.toString();
    }

    // MARK: - Light design: title, tabs, cards and icon-only buttons

    private String[] laidOutTabs;
    private final float[] tabTextWidths = new float[TABS], tabNameWidths = new float[TABS];   // with the arrow; the name alone
    private final int[] tabFilters = new int[TABS];   // how many filters narrow the tab
    private float lastTabRight, tabPad;
    private int firstTab;   // more tabs than fit: the first one in view (the others' rects are empty)
    private String emptyList = "";
    private float emptyListWidth;
    private String cardsListKey = "";

    private void layoutLight() {
        if (lTab == null) return;
        // Search keeps its 26 k padding; the tab pills fit the available room with 10 to 26 k per side.
        float pad = 26 * k, tabTop = L_TABBAR_TOP * k, tabBottom = (L_TABBAR_TOP + L_TABBAR_H) * k;
        // Search first, a tab like the others with the magnifier before its name; then the tabs.
        float icon = 26 * k, iw = Symbols.width(getContext(), "search", icon);
        float sw = iw + 12 * k + Math.max(lTabOn.measureText(Ui.tr("Search")), lTab.measureText(Ui.tr("Search")));
        topRects[SEARCH_SLOT].set(MARGIN * k - pad, tabTop, MARGIN * k - pad + sw + 2 * pad, tabBottom);
        snap(topRects[SEARCH_SLOT]);
        float x = topRects[SEARCH_SLOT].right + 22 * k;   // the first tab's pill grows 5 % when focused: it must clear the capsule
        String[] names = laidOutTabs = tabs();
        int n = nTabs();
        float textTotal = 0;
        for (int i = 0; i < n; i++) {
            tabNameWidths[i] = (i == tab ? lTabOn : lTab).measureText(names[i]);
            tabFilters[i] = filterCount(tabList.get(i));
            tabTextWidths[i] = tabNameWidths[i] + (i == tab && tabFilters[i] > 0 ? 26 * k : 0);
            textTotal += tabTextWidths[i];
        }
        tabPad = Rows.tabPad(textTotal, n, CONTENT_R * k - x, pad, 4 * k, 10 * k);
        firstTab = Rows.firstTab(tabTextWidths, n, tab, firstTab, 0, 2 * tabPad, 4 * k, CONTENT_R * k - x);
        lastTabRight = x;
        for (int i = 0; i < n; i++) {
            float width = tabTextWidths[i] + 2 * tabPad;
            if (i < firstTab || x + width > CONTENT_R * k + 1) {   // out of view: the tab before or after it brings it in
                topRects[i].setEmpty();
                if (i >= firstTab) x = Float.MAX_VALUE;   // nor any after it
                continue;
            }
            topRects[i].set(x, tabTop, x + width, tabBottom);
            snap(topRects[i]);
            lastTabRight = topRects[i].right;
            x += width + 4 * k;
        }
        float b = L_BUTTON * k, right = CONTENT_R * k, cy = L_BUTTON_CY * k;
        for (int i = lightButtons.size() - 1; i >= 0; i--) {
            topRects[TABS + i].set(right - b, cy - b / 2, right, cy + b / 2);
            right -= b + L_BUTTON_GAP * k;
        }
        tabMixed = n > 0 && openTab().languages.length != 1;
        layoutFilterRows();
        layoutCards();
        for (HomeApps.Item it : lightButtons) {
            Symbols.warm(getContext(), it.symbol, 27 * k);
            Symbols.warm(getContext(), it.symbol, 27 * k * 1.1f);
        }
        Symbols.warm(getContext(), "layers", 18 * k);
        Symbols.warm(getContext(), "search", 26 * k);
        Symbols.warm(getContext(), "search", 27 * k);
        Symbols.warm(getContext(), "mic", 27 * k);
        Symbols.warm(getContext(), "mic", 27 * k * 1.1f);
        Symbols.warm(getContext(), "close", 25 * k);
        Symbols.warm(getContext(), "close", 25 * k * 1.1f);
        Symbols.warmWeather(getContext(), 40 * k);
        layoutSearch();
        heroDirty = statusDirty = true;
    }

    // MARK: - The filter panel, from the right (OK on the open tab): a row per choice. Left and Right change a row
    // that takes one choice; languages and genres open their list (several at once); then Clear and Other picks

    private static final String CLEAR_FILTERS = "clear", FRESH = "fresh";
    private static final int ACCENT = 0xFF7FC6D8;   // a filter at work
    private static final int FILTERS_MAX = 8;
    private static final float F_LEFT = 1320, F_PAD = 40, F_TOP = 176, F_ROW_H = 96, F_STEP = 108;
    /** The rows: the tab's own list ("mode", "when", "side"), "window", "kind", "lang", "genre", CLEAR_FILTERS, FRESH. */
    private final List<String> filters = new ArrayList<>();
    private final String[] filterLabels = new String[FILTERS_MAX];
    private final float[] filterWidths = new float[FILTERS_MAX];
    private final String[] filterIcons = new String[FILTERS_MAX], filterCaps = new String[FILTERS_MAX];   // a row's symbol (null: none) and the small line saying what it filters ("": none)
    private static final float F_ICON = 28, F_TEXT = 76;   // the symbol's circle, and where the text starts after it
    private final int[] filterCounts = new int[FILTERS_MAX], filterAt = new int[FILTERS_MAX];   // a row of one choice: how many, and which is on
    private final boolean[] filterLit = new boolean[FILTERS_MAX];   // languages or genres chosen
    private final RectF fPanel = new RectF(), fRow = new RectF();
    private final Spring fp = new Spring(0.3f, 0.85f, 0), fpFocus = new Spring(0.26f, 0.85f, 0);
    private boolean fOpen, fOkDown;
    private int filterIndex;

    private Tabs.Tab openTab() {
        return tabList.get(Math.min(tab, nTabs() - 1));
    }

    /** How many filters narrow the tab's row: what Clear takes off. */
    private int filterCount(Tabs.Tab t) {
        // Only what narrows the list shown: the TamilRock side has no kind or genre row, so those chosen on another side don't count there.
        int languages = recs.tabLanguages(t).isEmpty() ? 0 : 1;
        if (recs.torrentsOn(t)) return languages + (recs.torrentCopies().isEmpty() ? 0 : 1) + (ytsOn(t) && !recs.ytsSort().isEmpty() ? 1 : 0);
        if (recs.favoritesOn(t)) languages += (recs.favShow().isEmpty() ? 0 : 1) + (recs.favSort().isEmpty() ? 0 : 1);
        return languages + (recs.tabKind(t).isEmpty() ? 0 : 1) + (recs.tabGenres(t).isEmpty() ? 0 : 1);
    }

    /** New & upcoming's YTS side: it has a Sort row of its own. */
    private boolean ytsOn(Tabs.Tab t) {
        return recs.torrentsOn(t) && Recs.YTS.equals(recs.otherWhen());
    }

    private boolean filtered(Tabs.Tab t) {
        return filterCount(t) > 0;
    }

    /** A filter that takes more than one choice: languages, genres, the TamilRock list's copies. */
    private static boolean several(String a) {
        return a.equals("lang") || a.equals("genre") || a.equals("copy");
    }

    private String severalOn(String a) {
        return a.equals("lang") ? recs.chosenLanguages(openTab()) : a.equals("copy") ? recs.torrentCopies() : recs.tabGenres(openTab());
    }

    /** The choices of a row that takes one; null for languages, genres, Clear and Other picks. */
    private String[] options(String a) {
        switch (a) {
            case "mode": return new String[] {"mode:trend", "mode:rated"};
            case "when": return Recs.radarrSetUp() ? new String[] {"when:", "when:" + Recs.OUT, "when:" + Recs.SOON, "when:" + Recs.TMV, "when:" + Recs.YTS}
                    : new String[] {"when:", "when:" + Recs.OUT, "when:" + Recs.SOON};
            case "show": return new String[] {"show:", "show:" + Recs.SHOW_HEARTS, "show:" + Recs.SHOW_TOP, "show:" + Recs.SHOW_ALL};
            case "sort": return ytsOn(openTab()) ? new String[] {"sort:", "sort:" + Recs.YTS_LATEST, "sort:" + Recs.YTS_TREND, "sort:" + Recs.YTS_POP}
                    : new String[] {"sort:", "sort:" + Recs.SORT_MINE, "sort:" + Recs.SORT_NEW, "sort:" + Recs.SORT_RATED};
            case "side": return JellyfinUser.on() ? new String[] {"side:", "side:" + Recs.WATCH, "side:" + Recs.FAV, "side:" + Recs.LIBRARY}
                    : new String[] {"side:", "side:" + Recs.FAV};   // without a library the watchlist is the list itself
            case "window": return recs.windows();
            case "region": return new String[] {"region:", "region:" + Languages.INTL, "region:" + Languages.INDIA, "region:" + Languages.SOUTH};
            case "kind": return new String[] {"kind:", "kind:movie", "kind:tv"};
            default: return null;
        }
    }

    /** Which of `options(a)` is on. */
    private String optionOn(String a) {
        switch (a) {
            case "mode": return Recs.rated(recs.trendingWindow()) ? "mode:rated" : "mode:trend";
            case "when": return "when:" + recs.otherWhen();
            case "side": return "side:" + recs.listSide();
            case "show": return "show:" + recs.favShow();
            case "sort": return "sort:" + (ytsOn(openTab()) ? recs.ytsSort() : recs.favSort());
            case "window": return recs.trendingWindow();
            case "region": return "region:" + recs.trendingRegion();
            default: return "kind:" + recs.tabKind(openTab());
        }
    }

    private void setOption(String o) {
        String value = o.substring(o.indexOf(':') + 1);
        if (o.startsWith("mode:")) recs.setTrendingWindow(value.equals("rated") ? Recs.RATED[Recs.RATED.length - 1] : Recs.TREND[0]);
        else if (o.startsWith("when:")) recs.setOtherWhen(value);
        else if (o.startsWith("side:")) recs.setListSide(value);
        else if (o.startsWith("show:")) recs.setFavShow(value);
        else if (o.startsWith("sort:") && ytsOn(openTab())) recs.setYtsSort(value);
        else if (o.startsWith("sort:")) recs.setFavSort(value);
        else if (o.startsWith("kind:")) recs.setTabKind(openTab(), value);
        else if (o.startsWith("region:")) recs.setTrendingRegion(value);
        else recs.setTrendingWindow(o);
    }

    /** The symbol in a row's circle; none on a row of one choice (its arrows and bars say what it is), but for Favorites' Show and Sort, which need their caption. */
    private static String filterIcon(String a) {
        switch (a) {
            case "lang": return "language";
            case "genre": return "genre";
            case "copy": return "hq";
            case "show": return "heart";
            case "sort": return "sort";
            case CLEAR_FILTERS: return "filter_off";
            case FRESH: return "shuffle";
            default: return null;
        }
    }

    /** What a list's row filters, above what is chosen: "Tamil" alone doesn't say it is a language. */
    private static String filterCap(String a) {
        String cap = a.equals("lang") ? Ui.tr("Languages") : a.equals("genre") ? Ui.tr("Genres") : a.equals("copy") ? Ui.tr("Quality")
                : a.equals("show") ? Ui.tr("filter|Show") : a.equals("sort") ? Ui.tr("Sort by") : "";
        return cap.toUpperCase(Ui.locale());
    }

    /** A copy's symbol in the quality list, or null. */
    private static String copySymbol(String action) {
        switch (action) {
            case "copy:" + Releases.CAM: return "videocam";
            case "copy:" + Releases.HD: return "quality";
            case "copy:" + Releases.BLURAY: return "disc";
            case "copy:720p": return "quality";
            case "copy:1080p": return "full_hd";
            case "copy:" + Releases.UHD: return "4k";
            default: return null;
        }
    }

    /** `brief`: too long for the row, so two choices are "Tamil +1" as well. */
    private String filterLabel(String a, boolean brief) {
        if (options(a) != null) return menuLabel(optionOn(a));
        if (!several(a)) return menuLabel(a);   // Clear, Other picks
        String[] on = severalOn(a).split(",");   // "Tamil", "Tamil, Telugu", then "Tamil +2"
        String first = menuLabel(a + ":" + on[0]);
        return on.length == 1 ? first : on.length == 2 && !brief ? first + ", " + menuLabel(a + ":" + on[1]) : first + " +" + (on.length - 1);
    }

    /** The row as TalkBack says it: every language or genre by name (the row says "+2"). */
    private String filterText(int i) {
        String a = filters.get(i);
        if (!several(a) || !filterLit[i]) return filterLabels[i];
        List<String> names = new ArrayList<>();
        for (String one : severalOn(a).split(",")) names.add(menuLabel(a + ":" + one));
        return TextUtils.join(", ", names);
    }

    private void layoutFilterRows() {
        Tabs.Tab t = openTab();
        String at = filterIndex < filters.size() ? filters.get(filterIndex) : "";
        filters.clear();
        if (t.trending) java.util.Collections.addAll(filters, "mode", "window");
        if (t.other) filters.add("when");
        if (t.watchlist) filters.add("side");
        boolean feed = recs.torrentsOn(t);   // films only, and no genre before TMDB's details
        if (recs.favoritesOn(t)) java.util.Collections.addAll(filters, "show", "sort");
        if (ytsOn(t)) filters.add("sort");
        if (!feed) filters.add("kind");
        if (t.trending) filters.add("region");   // then its languages, in the list under it
        if (recs.languageChoices(t).size() > 1) filters.add("lang");
        if (!feed && !recs.genreChoices(t).isEmpty()) filters.add("genre");
        if (feed && !recs.copyChoices().isEmpty()) filters.add("copy");
        if (filtered(t)) filters.add(CLEAR_FILTERS);
        filters.add(FRESH);
        filterIndex = Math.max(0, filters.contains(at) ? filters.indexOf(at) : Math.min(filterIndex, filters.size() - 1));
        fpFocus.target = filterIndex;
        if (dName == null) return;
        float room = (1920 - F_LEFT - 2 * F_PAD - 2 * Q_IN) * k - 60 * k;   // between the row's arrows
        for (int i = 0; i < filters.size(); i++) {
            String a = filters.get(i);
            String[] o = options(a);
            filterIcons[i] = filterIcon(a);
            filterCounts[i] = o == null || filterIcons[i] != null ? 0 : o.length;   // Show and Sort: a symbol and a caption, no bars
            filterAt[i] = o == null ? 0 : Math.max(0, Arrays.asList(o).indexOf(optionOn(a)));
            filterLit[i] = several(a) ? !severalOn(a).isEmpty() : filterCounts[i] == 0 && o != null && !optionOn(a).endsWith(":");
            filterCaps[i] = filterCap(a);
            float fits = filterIcons[i] == null ? room : room - (F_TEXT - 30) * k;   // the circle takes more than the left arrow did
            filterLabels[i] = filterLabel(a, false);
            if (dName.measureText(filterLabels[i]) > fits) filterLabels[i] = filterLabel(a, true);
            filterWidths[i] = dName.measureText(filterLabels[i]);
        }
    }

    private void filterRow(float index, RectF out) {
        float top = (F_TOP + index * F_STEP) * k;
        out.set((F_LEFT + F_PAD) * k, top, (1920 - F_PAD) * k, top + F_ROW_H * k);
    }

    /** Two strokes: pointing left (-1), right (1) or down (0). */
    private void chevron(Canvas c, float cx, float cy, int dir, int color) {
        float d = 6 * k;
        fill.setShader(null);
        fill.setColor(color);
        fill.setStrokeWidth(3 * k);
        fill.setStrokeCap(Paint.Cap.ROUND);
        if (dir == 0) {
            c.drawLine(cx - d, cy - d / 2, cx, cy + d / 2, fill);
            c.drawLine(cx, cy + d / 2, cx + d, cy - d / 2, fill);
        } else {
            c.drawLine(cx - dir * d / 2, cy - d, cx + dir * d / 2, cy, fill);
            c.drawLine(cx + dir * d / 2, cy, cx - dir * d / 2, cy + d, fill);
        }
        fill.setStrokeWidth(0);
    }

    private void drawFilterPanel(Canvas c) {
        float m = Ui.clamp(fp.value);
        if (m <= 0.001f || dName == null || laidOutTabs == null) return;
        if (!panelApart) panelGlass(c, m, fPanel, 80, 0);
        fill.setShader(null);
        int save = panelSave(c, m, fPanel.left - 4, 0, w, h);
        c.translate((1 - m) * 80 * k, 0);
        float in = Q_IN * k, pos = fpFocus.value, rad = 26 * k;
        c.drawText(laidOutTabs[Math.min(tab, nTabs() - 1)], (F_LEFT + F_PAD) * k + in, 112 * k, dTitle);
        int count = filters.size();
        for (int i = 0; i < count; i++) {
            filterRow(i, tmp);
            fill.setColor(0x12FFFFFF);
            c.drawRoundRect(tmp, rad, rad, fill);
        }
        filterRow(pos, tmp);   // the one highlight, sliding between the rows
        fill.setColor(0xFFFFFFFF);
        c.drawRoundRect(tmp, rad, rad, fill);
        for (int i = 0; i < count; i++) {
            filterRow(i, cell);
            float t = Ui.clamp(1 - Math.abs(i - pos));
            int n = filterCounts[i], ink = blend(filterLit[i] ? ACCENT : 0xFFFFFFFF, L_INK, t);
            float cy = n > 0 ? cell.top + 40 * k : cell.centerY(), base = cy + Ui.halfCap(dName);
            dName.setColor(ink);
            if (n == 0) {   // languages, genres, quality: OK opens their list; Clear; Other picks
                float tx = cell.left + in;
                if (filterIcons[i] != null) {
                    float icx = tx + F_ICON * k;
                    fill.setColor(blend(0x1AFFFFFF, 0x14000000, t));
                    c.drawCircle(icx, cy, F_ICON * k, fill);
                    Symbols.draw(getContext(), c, filterIcons[i], icx, cy, 24 * k, blend(0xFFFFFFFF, L_INK, t));
                    tx += F_TEXT * k;
                }
                if (!filterCaps[i].isEmpty()) {
                    fitPaint.set(dName);
                    fitPaint.setTextSize(16 * k);
                    fitPaint.setLetterSpacing(0.09f);
                    fitPaint.setColor(Ui.alpha(blend(0xFFFFFFFF, L_INK, t), 0.55f));
                    c.drawText(filterCaps[i], tx, cy - 13 * k, fitPaint);
                    base = cy + 28 * k;
                }
                c.drawText(filterLabels[i], tx, base, dName);
                if (several(filters.get(i)) || options(filters.get(i)) != null) chevron(c, cell.right - in - 6 * k, cy, 1, ink);
                continue;
            }
            // One choice: Left and Right change it; a bar per choice under it, the one that is on in colour
            c.drawText(filterLabels[i], cell.centerX() - filterWidths[i] / 2, base, dName);
            chevron(c, cell.left + in + 6 * k, cy, -1, Ui.alpha(ink, 0.3f + 0.7f * t));
            chevron(c, cell.right - in - 6 * k, cy, 1, Ui.alpha(ink, 0.3f + 0.7f * t));
            float gap = 7 * k, bw = (cell.width() - 2 * in - (n - 1) * gap) / n, x = cell.left + in, y = cell.bottom - 24 * k;
            for (int j = 0; j < n; j++, x += bw + gap) {
                fill.setColor(j == filterAt[i] ? blend(ACCENT, L_INK, t) : blend(0x59FFFFFF, 0x338C9196, t));
                c.drawRoundRect(x, y, x + bw, y + 5 * k, 2.5f * k, 2.5f * k, fill);
            }
        }
        dName.setColor(0xFFFFFFFF);
        c.restoreToCount(save);
    }

    private void openFilters() {
        if (fOpen || !picksOn() || nTabs() == 0) return;
        fOpen = true;
        fOkDown = false;
        fp.target = 1;
        filterIndex = 0;
        layoutFilterRows();
        fpFocus.snap(0);
        click.open();
        announceForAccessibility(laidOutTabs[Math.min(tab, nTabs() - 1)] + ". " + filterText(0));
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    private void closeFilters(boolean quiet) {
        fOpen = fOkDown = false;
        fp.target = 0;
        if (!quiet && running) click.move();
        rowMoved();   // the row it leaves on screen counts as shown now
        wake();
        toastLayer.invalidate();
        spoken.focusMoved();
    }

    private boolean fKey(KeyEvent e, boolean down) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    int step = code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1, last = filters.size() - 1;
                    // Past the last row comes the first, and the other way; a held key stops at the end
                    int to = e.getRepeatCount() == 0 ? wrap(filterIndex, step, last + 1) : Math.max(0, Math.min(last, filterIndex + step));
                    if (to != filterIndex) {
                        filterIndex = to;
                        fpFocus.target = to;
                        click.move();
                        announceForAccessibility(filterText(to));
                        wake();
                        toastLayer.invalidate();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && e.getRepeatCount() == 0) {   // not held: every step asks for another list
                    String a = filters.get(filterIndex);
                    String[] o = options(a);
                    boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
                    if (o != null) {
                        click.move();
                        setOption(o[wrap(Math.max(0, Arrays.asList(o).indexOf(optionOn(a))), right ? 1 : -1, o.length)]);
                        filtersChanged();
                        announceForAccessibility(filterText(filterIndex));
                    } else if (right && several(a)) {
                        filterAct();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) fOkDown = true;   // the OK that opened the panel came up before it: it never acts
                } else {
                    if (fOkDown && !e.isCanceled()) filterAct();
                    fOkDown = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && e.getRepeatCount() == 0) closeFilters(false);
                return true;
            default:
                return false;
        }
    }

    /** OK on a row: the list of languages or genres, Clear, Other picks; a row of one choice is done, and the panel closes. */
    private void filterAct() {
        String a = filters.get(filterIndex);
        Tabs.Tab t = openTab();
        if (a.equals(FRESH)) {
            closeFilters(true);
            otherPicks();
            return;
        }
        if (a.equals(CLEAR_FILTERS)) {
            click.open();
            if (recs.languageChoices(t).size() > 1) recs.setTabLanguages(t, "");
            if (t.trending) recs.setTrendingRegion("");
            if (recs.favoritesOn(t)) {
                recs.setFavShow("");
                recs.setFavSort("");
            }
            if (recs.torrentsOn(t)) {
                if (ytsOn(t)) recs.setYtsSort("");
                recs.setTorrentCopies("");
            } else {
                recs.setTabKind(t, "");
                recs.setTabGenres(t, "");
            }
            filtersChanged();
            return;
        }
        String[] o = options(a);
        boolean one = o != null && filterIcon(a) != null;   // Show, Sort: OK opens their choices as a list too (Left and Right step through them)
        if (!several(a) && !one) {
            closeFilters(false);
            return;
        }
        menuActions.clear();
        if (one) java.util.Collections.addAll(menuActions, o);
        else {
            menuActions.add(a + ":");
            for (String each : a.equals("lang") ? recs.languageChoices(t) : a.equals("copy") ? recs.copyChoices() : recs.genreChoices(t)) menuActions.add(a + ":" + each);
        }
        menuFilter = a;
        menuPills = FILTER;
        filterRow(filterIndex, fRow);
        openMenu(null, fRow);
        menuIndex = Math.max(0, menuActions.indexOf(chosen().split(",")[0]));
        aim(menuFocus, menuIndex, true);
    }

    /** What is checked in the open list, comma separated. */
    private String filterChosen() {
        if (!several(menuFilter)) return optionOn(menuFilter);
        return menuFilter + ":" + severalOn(menuFilter).replace(",", "," + menuFilter + ":");
    }

    /** OK in the list of languages or genres: each on or off, and it stays open for the next. */
    private void chooseFilter(String a) {
        Tabs.Tab t = openTab();
        click.open();
        if (!several(menuFilter)) {   // Show, Sort: one choice, and the list closes on it
            setOption(a);
            closeMenu();
            filtersChanged();
            announceForAccessibility(filterText(filterIndex));
            return;
        }
        boolean language = menuFilter.equals("lang");
        String one = a.substring(a.indexOf(':') + 1);
        boolean copy = menuFilter.equals("copy");
        String now = one.isEmpty() ? "" : Rows.toggled(severalOn(menuFilter), one, language ? recs.languageChoices(t) : copy ? recs.copyChoices() : Genres.offered(recs.tabKind(t)));
        if (language) recs.setTabLanguages(t, now);
        else if (copy) recs.setTorrentCopies(now);
        else recs.setTabGenres(t, now);
        filtersChanged();
        layoutMenu();
        announceForAccessibility(pillLabel(a, chosen()));
    }

    /** After a choice in the panel: the row follows from its first card. */
    private void filtersChanged() {
        cardHeld = false;
        updateCards();   // lays the line out again too: the choice counted up in Recs
        retarget(true);
        invalidateOverlays();
    }

    /**
     * The cards as an accordion: one wide, the others tall, the wide one being the featured card (cardWide, animated).
     * The widths share the same row, so the row stays the same width however the springs stand.
     */
    private void layoutCards() {
        float top = L_CARDS_TOP * k, ch = L_CARD_H * k, g = L_CARD_GAP * k, left = MARGIN * k, tall = L_TALL_W * k;
        float wide = (CONTENT_R - MARGIN) * k - (VISIBLE - 1) * (tall + g);
        float total = 0;
        for (Spring s : cardWide) total += Math.max(0, s.value);
        float x = left;
        for (int i = 0; i < cardRects.length; i++) {
            float w = total > 0.001f ? Math.max(0, cardWide[i].value) / total : (i == 0 ? 1 : 0);
            cardShare[i] = w;
            float cw = tall + (wide - tall) * w;
            cardRects[i].set(x, top, x + cw, top + ch);
            snap(cardRects[i]);
            x += cw + g;
        }
    }

    /** Slots in use: VISIBLE, or fewer picks. */
    private int visible() {
        return Math.min(VISIBLE, cards.size());
    }

    /** The pick shown in a slot (the window starts at cardStart). */
    private int cardAt(int slot) {
        return cards.isEmpty() ? 0 : (cardStart + slot) % cards.size();
    }

    /** The slot of a pick that is in the window. */
    private int slotOf(int card) {
        int n = cards.size();
        return n == 0 ? 0 : ((card - cardStart) % n + n) % n;
    }

    /** The background follows the featured card (picks on; otherwise updatePicks decides). */
    private void showFeaturedBackdrop() {
        if (!picksOn() || cards.isEmpty()) return;
        Backdrop b = recs.backdrop(cards.get(cardAt(Math.min(featured, visible() - 1))));
        if (b != null) showBackdrop(b);
    }

    /** The three cards of the current tab (Explore, Movies, Shows) and the background taken from the featured one. */
    private void updateCards() {
        Tabs.Tab current = tabList.get(Math.min(tab, nTabs() - 1));
        if (lTab != null && laidOutTabs != tabs()) layoutLight();
        recs.setCurrent(current);
        List<Recs.Pick> list = recs.now(current);
        String listKey = current.watchlist ? recs.rowKey(current) : "";
        boolean anotherList = !listKey.equals(cardsListKey);
        cardsListKey = listKey;
        if (anotherList || !samePicks(list, cards)) {
            // A rated card left the row: the window stays where it was (it starts at its first card that is still
            // there) and the focus keeps its slot. Starting again at 0 with the old index put the focus on a slot past
            // the window: no card wide, the wide slot drawn with the tall picture, until the next key.
            // The same while you are elsewhere after a card that is still in the row (cardHeld): more cards arriving must not send the row back to its start.
            boolean held = zone == Z_CARDS || (cardHeld && !anotherList && cardIndex < cards.size() && list.contains(cards.get(cardIndex)));
            int slot = Math.min(slotOf(cardIndex), VISIBLE - 1), start = 0;
            if (held && list.size() > VISIBLE) {
                for (int i = 0; i < visible(); i++) {
                    int at = list.indexOf(cards.get(cardAt(i)));
                    if (at < 0) continue;
                    start = at;
                    break;
                }
            }
            cards = list;
            cardStart = Math.min(start, Math.max(0, list.size() - VISIBLE));   // the window never runs past the row's end
            featuredCard = -1;
            cardIndex = list.isEmpty() ? 0 : cardAt(Math.min(slot, visible() - 1));
            featured = Math.min(featured, Math.max(0, visible() - 1));
            if (!held || list.isEmpty()) {   // new picks while elsewhere: the first one leads, as before
                cardHeld = false;
                cardIndex = featured = 0;
                aim(cardWide, 0, false);
            }
            if (zone == Z_CARDS && list.isEmpty()) {
                zone = Z_SHELF;
            }
            retarget(false);   // the wide slot and the focus follow (a rated card left: fewer slots)
        }
        for (Recs.Pick p : cards) p.verdict = Account.verdict(getContext(), Recs.key(p));
        emptyList = "";
        if (cards.isEmpty() && recs.favoritesOn(current)) {
            emptyList = recs.reloading(current) ? "" : filtered(current) ? Ui.tr("Nothing here with these filters")
                    : Ui.tr("Nothing here yet: press the heart on a title's page, or rate one Good or Loved it");
        } else if (current.watchlist && cards.isEmpty()) {
            emptyList = listNote(current);
        } else if (cards.isEmpty() && recs.torrentsOn(current)) {
            boolean yts = Recs.YTS.equals(recs.otherWhen());   // its list doesn't come through Radarr
            int state = yts ? Radarr.OK : recs.torrentsState();
            emptyList = yts && recs.ytsFailed() ? Ui.trf("{name} didn't answer. Try again in a moment.", "name", "YTS")
                    : state == Radarr.UNREACHABLE || state == Radarr.UNAUTHORIZED ? dlFailText(state, "")
                    : state != Radarr.OK ? Ui.tr("Radarr sent an answer I couldn't read.")
                    : filtered(current) && !recs.reloading(current) && !recs.loadingMore(current) ? Ui.tr("Nothing here with these filters") : "";
        } else if (cards.isEmpty() && filtered(current) && !recs.loadingMore(current)) {
            emptyList = Ui.tr("Nothing here with these filters");
        }
        if (lCardMeta != null) emptyListWidth = lCardMeta.measureText(emptyList);
        rowMoved();   // this tab's cards first...
        if (pulling) {
            boolean there = zone == Z_CARDS && cardIndex < cards.size() && Recs.key(cards.get(cardIndex)).equals(pullKey);
            if (there && cardIndex + 1 < cards.size() && !infoOpen && !menuOpen && !covered()) {   // they came: on to the first of them
                pulling = false;
                if (slotOf(cardIndex) < visible() - 1) {
                    cardIndex++;
                    slide.target = 0;
                } else {
                    slidePick = cardStart;
                    cardStart++;
                    cardIndex++;
                    startSlide(1);
                }
                heroDirty = true;
                retarget(false);
                click.move();
                rowMoved();
            } else if (!there || !recs.loadingMore(current)) {
                unpull();
            }
        }
        // ...then the other tabs', so switching shows them at once; not in the TV's first minutes, when the system starts
        // dozens of apps: 20-odd photo decodes (~200 ms each) on top made the whole start-up drag.
        long settle = SETTLE_MS - SystemClock.elapsedRealtime();
        handler.removeCallbacks(preloadOtherTabs);
        if (settle > 0) handler.postDelayed(preloadOtherTabs, settle);
        else preloadOtherTabs.run();
        // Picks bring their own background; without them (no TMDB key), your photo if there is one.
        boolean own = !picksOn() && Photos.on(getContext());
        Backdrop b = own ? Photos.backdrop(getContext(), ownReady)
                : cards.isEmpty() ? null : recs.backdrop(cards.get(cardAt(Math.min(featured, visible() - 1))));
        if (b != null || (cards.isEmpty() && !own)) showBackdrop(b);
        heroDirty = true;
        spoken.focusMoved();    // new picks under the focused card
    }

    /** Why the My list tab shows no cards; "" while that isn't known. */
    private String listNote(Tabs.Tab t) {
        boolean jellyfin = JellyfinUser.on(), library = Recs.LIBRARY.equals(recs.listSide());
        if (!library) {
            Account.TokenState token = Account.tokenState();
            if (token == Account.TokenState.MISSING) return Ui.tr("No TMDB account token on the TV yet.");
            if (token == Account.TokenState.REFUSED) return Ui.tr("TMDB refused its token: connect the account again in Connected Services");
        }
        if (jellyfin && !Recs.WATCH.equals(recs.listSide())) {
            switch (recs.libraryState()) {
                case Jellyfin.OK: if (!recs.libraryFetched()) return ""; break;
                case Jellyfin.UNREACHABLE: return Ui.tr("Jellyfin doesn't answer: its computer may be off or asleep");
                case Jellyfin.UNAUTHORIZED: return Ui.tr("Jellyfin refused its key");
                default: return Ui.tr("Jellyfin gave no usable answer");
            }
        }
        if (filtered(t)) return Ui.tr("Nothing here with these filters");
        return library ? Ui.tr("Your Jellyfin library is empty") : recs.watchlistFetched() ? Ui.tr("Your watchlist is empty") : "";
    }

    private static final long SETTLE_MS = 120_000;   // time since power on before the other tabs' photos are built
    private final Runnable preloadOtherTabs = this::preloadOtherTabsNow;

    private void preloadOtherTabsNow() {
        if (!running || tabList.isEmpty()) return;   // in another app: the next updateCards does it
        Tabs.Tab current = tabList.get(Math.min(tab, nTabs() - 1));
        for (Tabs.Tab t : tabList) {   // the cards a tab opens with, and one more
            if (t == current) continue;
            List<Recs.Pick> row = recs.now(t);
            for (int i = 0; i < Math.min(VISIBLE + 1, row.size()); i++) recs.backdrop(row.get(i));
        }
    }

    /** Your photo's background is ready (or new photos came in): draw it. */
    private final Runnable ownReady = () -> {
        if (running) updatePicks();
    };

    private void selectTab(int index) {
        if (index == tab || index >= nTabs()) return;
        keepPlace();
        tab = index;
        cardHeld = false;
        reloadingTab = null;
        Tabs.Tab t = tabList.get(index);
        if (t.watchlist || recs.torrentsOn(t)) reloadTab(30_000);
        layoutLight();   // the selected name is in bold
        retarget(true);
        updateCards();
        restorePlace();
        heroDirty = true;
    }

    /** Where the open tab's row is left: coming back to the tab (or the TV starting again) continues there. */
    private void keepPlace() {
        if (tab < nTabs() && cardStart < cards.size() && cardIndex < cards.size()) {
            tabPlace.put(tabList.get(tab).id, new String[] {Recs.key(cards.get(cardStart)), Recs.key(cards.get(cardIndex))});
        }
    }

    private void restorePlace() {
        String[] place = nTabs() == 0 ? null : tabPlace.get(tabList.get(Math.min(tab, nTabs() - 1)).id);
        int n = cards.size(), first = -1, focus = -1;
        for (int i = 0; place != null && i < n; i++) {
            String key = Recs.key(cards.get(i));
            if (key.equals(place[0])) first = i;
            if (key.equals(place[1])) focus = i;
        }
        if (first > 0 || focus > 0) {   // its cards are still in the row (other picks since: from the first one)
            cardStart = Math.max(0, Math.min(n - VISIBLE, Math.max(first, 0)));
            cardIndex = focus >= cardStart && focus < cardStart + visible() ? focus : cardStart;
            featured = slotOf(cardIndex);
            cardHeld = true;   // Down from the tabs lands on it, and more cards arriving leave the row there
            retarget(true);
            rowMoved();
            heroDirty = true;
        }
    }

    private static final String PLACE = "place-";   // in the saved state: one per tab
    private final java.util.Map<String, String[]> tabPlace = new java.util.HashMap<>();   // by tab id: the keys of the window's first card and of the focused one

    /** The open tab's cards fetched again (unless fetched less than `olderThan` ms ago); they shimmer until they come. */
    private void reloadTab(long olderThan) {
        if (!picksOn() || nTabs() == 0) return;
        Tabs.Tab t = tabList.get(Math.min(tab, nTabs() - 1));
        if (!recs.reload(t, olderThan)) return;
        reloadingTab = t;
        reloadAt = SystemClock.uptimeMillis();
        if (olderThan == 0) click.move();
        heroDirty = true;
        wake();
    }

    private Tabs.Tab reloadingTab;   // OK on the tab: its list is being fetched again
    private long reloadAt;

    private boolean reloadingCards() {
        return reloadingTab != null && SystemClock.uptimeMillis() - reloadAt < 20_000 && recs.reloading(reloadingTab);
    }

    /** "Other picks": a new row for the open tab, from its first card (OK on the tab's name, or in a card's menu). */
    private void otherPicks() {
        if (!picksOn() || nTabs() == 0) return;
        recs.fresh(tabList.get(Math.min(tab, nTabs() - 1)));
        click.move();
        cards = new ArrayList<>();
        cardStart = cardIndex = 0;
        cardHeld = false;
        updateCards();
    }

    private boolean endLoading;   // the focus is on the row's last card and the next ones are on their way

    /**
     * After the row or its window changed: the pictures of the cards on screen and around them are asked for (a long
     * row's others are let go: Recs keeps a few dozen), the ones in the slots count as shown, and near the row's end
     * the next cards are asked for.
     */
    private void rowMoved() {
        endLoading = false;
        if (!picksOn() || nTabs() == 0 || cards.isEmpty()) {
            if (picksOn() && nTabs() > 0 && running) {   // everything was shown lately: deeper, the row's shape in gray meanwhile
                recs.more(tabList.get(Math.min(tab, nTabs() - 1)));
                endLoading = recs.loadingMore(tabList.get(Math.min(tab, nTabs() - 1)));
            }
            return;
        }
        int n = cards.size();
        for (int i = Math.max(0, cardStart - 1); i < Math.min(n, cardStart + VISIBLE + 3); i++) recs.backdrop(cards.get(i));
        if (!running) return;
        Tabs.Tab t = tabList.get(Math.min(tab, nTabs() - 1));
        if (!fOpen) recs.shown(cards.subList(cardStart, Math.min(n, cardStart + VISIBLE)));
        if (n - 1 - cardIndex < 3 || n < Recs.CARDS) recs.more(t);
        endLoading = zone == Z_CARDS && cardIndex == n - 1 && recs.loadingMore(t);
    }

    /** The row ends here (dir 1: its last card, -1: its first): it gives a little and comes back. */
    private void bump(int dir) {
        slidePick = -1;
        slide.snap(-0.12f * dir);
        slide.target = 0;
    }

    private static final float PULL = 0.2f;   // of a slot: how far the row moves over for the card on its way
    private boolean pulling;                  // Right on the row's last card while its next ones load
    private final RectF pullRect = new RectF();
    private String pullKey = "";              // the card the focus was on then

    /**
     * Right on the row's last card while the next ones are on their way: the row makes room (a gray card with the
     * loading light comes in at the edge) and, when they arrive, the focus moves on to the first of them
     * (updateCards). False: nothing is coming, the row's end.
     */
    private boolean pull() {
        Tabs.Tab t = tabList.get(Math.min(tab, nTabs() - 1));
        recs.more(t);
        if (!recs.loadingMore(t)) return false;
        pulling = true;
        pullKey = Recs.key(cards.get(cardIndex));
        slidePick = -1;
        slide.target = -PULL;
        return true;
    }

    /** Nothing came, or the focus went elsewhere: the row goes back to its place. */
    private void unpull() {
        pulling = false;
        slide.target = 0;
        heroDirty = true;
        wake();
    }

    /**
     * Background: the first card's photo, heavily blurred and almost white; without it, a light gradient. At night, the
     * same photo almost black (or a dark gradient), drawn on top during the transition.
     */
    private void drawLightSky(Canvas c) {
        long up = SystemClock.uptimeMillis();
        float e = bgFadeAt == 0 ? 1 : fadeEase(bgFadeAt, up);
        boolean fading = bgFadeAt != 0;
        // Drawer open: the background lightens (by day) or darkens (at night), as a filter on the drawing itself.
        android.graphics.ColorFilter v = veil(tone(0.32f, 0.42f) * Math.max(Ui.clamp(drawer.value), 0.45f * Ui.clamp(peek.value)), blend(0xFFFFFFFF, 0xFF000000, night));
        if (bgTo == null || (fading && bgFrom == null)) {
            if (lightGradient == null) lightGradient = Ui.gradient(h, 0xFFF5F5F7, 0xFFE2E2E7);
            if (nightGradient == null) nightGradient = Ui.gradient(h, 0xFF1C1C1E, 0xFF0B0B0D);
            fill.setColorFilter(v);
            fill.setColor(0xFF000000);
            if (night < 0.999f) {
                fill.setShader(lightGradient);
                c.drawRect(screen, fill);
            }
            if (night > 0.001f) {
                fill.setShader(nightGradient);
                fill.setAlpha(Math.round(255 * night));
                c.drawRect(screen, fill);
                fill.setAlpha(255);
            }
            fill.setShader(null);
            fill.setColorFilter(null);
        }
        imagePaint.setColorFilter(v);
        if (fading && bgFrom != null && bgTo != null && mixSky(e)) {
            drawImage(c, skyMix, 1);
        } else {
            if (fading && bgFrom != null) drawLightImage(c, bgFrom, bgTo == null ? 1 - e : 1);
            if (bgTo != null) drawLightImage(c, bgTo, fading ? e : 1);
        }
        imagePaint.setColorFilter(null);
    }

    /**
     * The two backgrounds of a fade, mixed here into one small image (they are 192 × 108, scaled up on screen), so the
     * fade draws the screen once per frame as a still background does. Drawn one over the other, the second full-screen
     * pass cost a TCL's GPU 10 ms more per frame (24 ms in all: every frame of every fade came late). False when a
     * background has no such pixels (your own photo) or day is turning to night: then they are drawn one over the other.
     */
    private boolean mixSky(float e) {
        if (night > 0.001f && night < 0.999f) return false;
        int[] from = bgFrom.skyPixels(night >= 0.999f), to = bgTo.skyPixels(night >= 0.999f);
        if (from == null || to == null) return false;
        if (skyMix == null) {
            skyMix = Bitmap.createBitmap(Backdrop.FW, Backdrop.FH, Bitmap.Config.ARGB_8888);
            skyMixPx = new int[Backdrop.FW * Backdrop.FH];
        }
        int f = Math.round(Ui.clamp(e) * 256), g = 256 - f;   // red and blue together, then green: integers only, 20 000 pixels a frame
        for (int i = 0; i < skyMixPx.length; i++) {
            int x = from[i], y = to[i];
            skyMixPx[i] = 0xFF000000 | ((((x & 0xFF00FF) * g + (y & 0xFF00FF) * f) >> 8) & 0xFF00FF) | ((((x & 0xFF00) * g + (y & 0xFF00) * f) >> 8) & 0xFF00);
        }
        skyMix.setPixels(skyMixPx, 0, Backdrop.FW, 0, 0, Backdrop.FW, Backdrop.FH);
        return true;
    }

    private Bitmap skyMix;
    private int[] skyMixPx;

    /** A small chevron at the end of the tabs in view: there are more that way. */
    private void drawMoreTabs(Canvas c, float x, int dir) {
        chevron(c, x + dir * 8 * k, (L_TABBAR_TOP + L_TABBAR_H / 2) * k, dir, tone(L_DIM, 0x99FFFFFF));
    }

    private void drawLightImage(Canvas c, Backdrop b, float alpha) {
        if (night < 0.999f || b.nightImage() == null) drawImage(c, b.lightImage(), alpha);
        if (night > 0.001f) drawImage(c, b.nightImage(), alpha * night);
    }

    private void drawLightTop(Canvas c) {
        applyTone();
        if (!picksOn()) {
            drawClock(c);
            if (!Kids.on()) {
                String text = Ui.tr("Add your free TMDB key in Free My TV → Connected Services to see picks here");
                c.drawText(text, MARGIN * k, 259 * k, lCardMeta);   // over the date: the weather and the quotes are under it
            }
            if (HomeData.coinCount() > 0) drawQuotes(c);
            return;
        }
        String hello = Config.TITLE.trim().isEmpty() ? Ui.tr("For You") : Config.TITLE.trim();
        drawTitle(c, hello);
        drawClockLine(c, lineLeft());
        drawSearchTab(c);
        // Text tabs (the selected one in bold, in the main text color); with focus on the tabs, the selected one gets
        // the white pill with a shadow and grows a little (the tvOS focus).
        float focus = Ui.clamp(topFocus[tab].value);
        for (int i = 0; i < nTabs(); i++) {
            RectF r = topRects[i];
            if (r.isEmpty()) {   // more tabs than fit: the ones beside it say so
                if (i == firstTab - 1) drawMoreTabs(c, topRects[firstTab].left, -1);
                else if (i > firstTab && !topRects[i - 1].isEmpty()) drawMoreTabs(c, topRects[i - 1].right, 1);
                continue;
            }
            if (i == tab && focus < 0.99f) {   // focus elsewhere: a soft glass pill still says which tab's picks these are
                float rr = r.height() / 2, rest = 1 - focus;
                fill.setShader(null);
                fill.setColor(Ui.alpha(tone(0xFF000000, 0xFFFFFFFF), tone(0.07f, 0.14f) * rest));
                c.drawRoundRect(r, rr, rr, fill);
                border.setColor(Ui.alpha(tone(0xFF000000, 0xFFFFFFFF), tone(0.1f, 0.2f) * rest));
                c.drawRoundRect(r, rr, rr, border);
            }
            if (i == tab && focus > 0.01f) {
                float s = 1 + 0.05f * focus;
                cell.set(r.centerX() - r.width() * s / 2, r.centerY() - r.height() * s / 2,
                        r.centerX() + r.width() * s / 2, r.centerY() + r.height() * s / 2);
                float rr = cell.height() / 2;
                if (focus > 0.01f) {
                    tmp.set(cell);
                    tmp.offset(0, 8 * k * focus);
                    shadow.setColor(Ui.alpha(0xFF000000, tone(0.22f, 0.4f) * focus));
                    shadows.draw(c, tmp, rr, SHADOW_BLUR * k, shadow);
                }
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, focus));
                c.drawRoundRect(cell, rr, rr, fill);
            }
            Paint p = i == tab ? lTabOn : lTab;
            if (i == tab) lTabOn.setColor(blend(tone(L_INK, WHITE), L_INK, focus));   // always dark on the white pill
            float x = i == tab ? r.left + tabPad : r.centerX() - tabTextWidths[i] / 2;
            c.drawText(laidOutTabs[i], x, r.centerY() + Ui.halfCap(p), p);
            x += tabNameWidths[i];
            if (i == tab && tabFilters[i] > 0) chevron(c, x + 19 * k, r.centerY() + 1 * k, 0, Ui.alpha(p.getColor(), 0.7f + 0.3f * focus));   // the open tab is filtered
        }
        int top = -1;
        for (int i = 0; i < VISIBLE; i++) if (cardFocus[i].value > 0.02f && (top < 0 || cardFocus[i].value > cardFocus[top].value)) top = i;
        drawLeavingCard(c);
        for (int i = 0; i < VISIBLE; i++) if (i != top) drawLightCard(c, i);
        if (top >= 0) drawLightCard(c, top);
        if (pulling && slide.value < -0.001f && !cards.isEmpty()) {   // the next card's place, loading, past the last slot
            slotRect(visible() + slide.value, pullRect);
            drawLightCard(c, null, pullRect, 0, 0, Math.min(1, -slide.value / PULL));
        }
        if (!emptyList.isEmpty() && cards.isEmpty() && !recs.fetching()) {
            c.drawText(emptyList, (MARGIN + CONTENT_R) * k / 2 - emptyListWidth / 2,
                    cardRects[0].centerY() + Ui.halfCap(lCardMeta), lCardMeta);
        }
        if (HomeData.coinCount() > 0) drawQuotes(c);
    }

    private Paint lLine;
    private String lineTemp = "", lineSymbol, lineClock = "", lineDate = "";
    private float lineClockW;
    private String lineWidest = "";
    /** Today at 22:58: the widest the time gets, a two-digit hour ("10:58 PM"). */
    private static final long WIDEST_AT;
    static {
        java.util.Calendar at = java.util.Calendar.getInstance();
        at.set(java.util.Calendar.HOUR_OF_DAY, 22);
        at.set(java.util.Calendar.MINUTE, 58);
        WIDEST_AT = at.getTimeInMillis();
    }   // the widest time ("10:58 PM"): the date and the weather never move when the time changes

    private Paint spin;
    private boolean startupDone, startupShown, netUp;
    private long netCheckedAt;
    private static final long STARTUP_MS = 300_000;   // only in the first minutes after a power on

    /**
     * While the TV is starting, what the home screen still waits for (Wi-Fi, the apps, the picks, their pictures), or null
     * once all is in: then never again in this process (the time takes its place for good).
     */
    private String startupStep() {
        if (startupDone) return null;
        if (SystemClock.elapsedRealtime() > STARTUP_MS || !picksOn()) return finishStartup();
        if (!startupShown) handler.post(this::wake);   // the spinner turns from its first frame
        long up = SystemClock.uptimeMillis();
        if (up - netCheckedAt > 1000) {   // a binder call: once a second, not every frame
            netCheckedAt = up;
            netUp = HomeApps.wifiOn || connectivity().getActiveNetwork() != null;   // a cable counts too
        }
        if (!netUp) return Ui.tr("Connecting to Wi-Fi\u2026");
        if (shelf.isEmpty()) return Ui.tr("Loading your apps\u2026");
        if (cards.isEmpty() && emptyList.isEmpty()) return Ui.tr("Finding your picks\u2026");
        for (Recs.Pick p : cards) if (recs.backdrop(p) == null) return Ui.tr("Loading the pictures\u2026");
        return finishStartup();
    }

    private String finishStartup() {
        startupDone = true;
        if (startupShown) heroLayer.invalidate();   // the time comes back
        return null;
    }

    private static final float TITLE_SPACING = 0.2f;   // in ems; Android puts half of it on each side of a letter
    private Shader titleShade;
    private float titleShadeX, titleShadeW;
    private int titleShadeInk;

    private float titleLeft(String hello) {
        return MARGIN * k - Ui.leftBearing(lTitle, hello) - TITLE_SPACING / 2 * lTitle.getTextSize();
    }

    /** The title's letters, without the spacing around them. */
    private float titleWidth(String hello) {
        return lTitle.measureText(hello) - TITLE_SPACING * lTitle.getTextSize();
    }

    /**
     * The title: wide heavy letters that go from the text color to the color of the photo behind them, and a short bar
     * of that color under the first one. Drawn in the photo's color, then again with a shade of the text color that
     * thins out to the right: the shade is made once, so a fade between two photos allocates nothing.
     */
    private void drawTitle(Canvas c, String hello) {
        float x = titleLeft(hello), left = x + TITLE_SPACING / 2 * lTitle.getTextSize(), w = titleWidth(hello);
        int ink = dark() >= 0.5f ? WHITE : L_INK, tint = titleTint(ink);
        lTitle.setColor(tint);
        c.drawText(hello, x, L_TITLE_BASE * k, lTitle);
        if (tint != ink) {
            if (titleShade == null || titleShadeX != left || titleShadeW != w || titleShadeInk != ink) {
                titleShade = new LinearGradient(left, 0, left + w, 0, new int[] {ink, Ui.alpha(ink, 0.45f), Ui.alpha(ink, 0)},
                        new float[] {0, 0.55f, 1}, Shader.TileMode.CLAMP);
                titleShadeX = left;
                titleShadeW = w;
                titleShadeInk = ink;
            }
            lTitle.setColor(ink);
            lTitle.setShader(titleShade);
            c.drawText(hello, x, L_TITLE_BASE * k, lTitle);
            lTitle.setShader(null);
        }
        fill.setShader(null);
        fill.setColor(tint);
        cell.set(left, 138 * k, left + 64 * k, 144 * k);
        c.drawRoundRect(cell, 3 * k, 3 * k, fill);
    }

    /** The color of the photo behind the title, crossing over as the background fades; `ink` where a photo has none. */
    private int titleTint(int ink) {
        boolean atNight = dark() >= 0.5f;
        int to = bgTo == null ? 0 : bgTo.tint(atNight);
        if (to == 0) to = ink;
        if (bgFadeAt == 0) return to;
        int from = bgFrom == null ? 0 : bgFrom.tint(atNight);
        return blend(from == 0 ? ink : from, to, fadeEase(bgFadeAt, SystemClock.uptimeMillis()));
    }

    private float lineLeft() {
        String hello = Config.TITLE.trim().isEmpty() ? Ui.tr("For You") : Config.TITLE.trim();
        return titleLeft(hello) + TITLE_SPACING / 2 * lTitle.getTextSize() + titleWidth(hello) + 64 * k;
    }

    private float lineLimit() {
        return lightButtons.isEmpty() ? CONTENT_R * k : topRects[TABS].left - 40 * k;
    }

    /** After the title: the time · the date · the weather now, on the title's middle; left out where it would reach the buttons. */
    private void linePaints() {
        if (lLine != null) return;
        lLine = Ui.text(Ui.medium, 32 * k, 0xFFFFFFFF);
        lLine.setFontFeatureSettings("tnum");   // every digit as wide as the others
        noteLine = new TextPaint(Ui.text(Ui.semibold, 30 * k, 0xFFFFFFFF));
    }

    private void drawClockLine(Canvas c, float x) {
        linePaints();   // a notice that comes before the first frame is laid out for the line too (it showed as a pill over the buttons)
        float note = toastLine != null && noticeOnLine() ? toastAlpha() : 0, keep = 1 - note;
        String step = note > 0.001f ? null : startupStep();
        if (step != null) {   // the TV is starting: a spinner, "Getting your TV ready" and what it waits for, in the time's place
            float mid0 = L_TITLE_BASE * k - Ui.cap(lTitle) / 2, r = 12 * k;
            if (spin == null) {
                spin = new Paint(Paint.ANTI_ALIAS_FLAG);
                spin.setStyle(Paint.Style.STROKE);
                spin.setStrokeCap(Paint.Cap.ROUND);
            }
            spin.setStrokeWidth(3 * k);
            spin.setColor(Ui.alpha(tone(L_INK, WHITE), 0.22f));
            c.drawCircle(x + 14 * k, mid0, r, spin);
            spin.setColor(tone(L_INK, WHITE));
            tmp.set(x + 14 * k - r, mid0 - r, x + 14 * k + r, mid0 + r);
            c.drawArc(tmp, (SystemClock.uptimeMillis() % 900) * 0.4f, 90, false, spin);
            noteLine.setTextSize(32 * k);
            noteLine.setColor(tone(L_INK, WHITE));
            String ready = Ui.tr("Getting your TV ready");
            float tx = x + 44 * k, base = mid0 + Ui.halfCap(noteLine);
            c.drawText(ready, tx, base, noteLine);
            tx += noteLine.measureText(ready);
            lLine.setColor(Ui.alpha(tone(L_INK, WHITE), 0.62f));
            float sx = tx + lLine.measureText(" \u00b7 ");
            if (sx + lLine.measureText(step) <= lineLimit()) {   // a long step (a translation) is left out, not under the buttons
                c.drawText(" \u00b7 ", tx, base, lLine);
                c.drawText(step, sx, base, lLine);
            }
            startupShown = true;
            return;
        }
        if (note > 0.001f) {   // the notice in the line's place: its kind's icon, then its words
            float mid0 = L_TITLE_BASE * k - Ui.cap(lTitle) / 2, rise = (1 - note) * 8 * k;
            Symbols.draw(getContext(), c, toastSymbol, x + 15 * k, mid0 + rise, 28 * k, Ui.alpha(NOTE_COLOR[toastKind], note));
            toastLine.getPaint().setColor(Ui.alpha(tone(L_INK, WHITE), note));
            c.save();
            c.translate(x + 50 * k, mid0 + rise - toastLine.getHeight() / 2f);
            toastLine.draw(c);
            c.restore();
        }
        if (keep <= 0.001f) return;
        float base = L_TITLE_BASE * k - (Ui.cap(lTitle) - Ui.cap(lLine)) / 2, mid = base - Ui.cap(lLine) / 2;
        float sep = lLine.measureText(" \u00b7 "), sym = lineSymbol == null ? 0 : 34 * k + 8 * k;
        if (lineClockW == 0) lineClockW = lLine.measureText(lineWidest);
        float clockW = Math.max(lineClockW, lLine.measureText(lineClock));
        float width = clockW + sep + lLine.measureText(lineDate) + (lineSymbol == null ? 0 : sep + sym + lLine.measureText(lineTemp));
        if (lineClock.isEmpty() || x + width > lineLimit()) return;
        int ink = Ui.alpha(tone(L_INK, WHITE), keep), dim = Ui.alpha(tone(L_INK, WHITE), 0.62f * keep);
        lLine.setColor(ink);
        c.drawText(lineClock, x, base, lLine);
        x += clockW;
        lLine.setColor(dim);
        c.drawText(" \u00b7 ", x, base, lLine);
        x += sep;
        c.drawText(lineDate, x, base, lLine);
        x += lLine.measureText(lineDate);
        if (lineSymbol != null) {
            c.drawText(" \u00b7 ", x, base, lLine);
            x += sep;
            Symbols.draw(getContext(), c, lineSymbol, x + 17 * k, mid, 26 * k, dim);
            c.drawText(lineTemp, x + sym, base, lLine);
        }
    }

    private boolean picksOn() {
        return Recs.hasKey(getContext());
    }

    /**
     * The Search tab: a glass capsule (like the round buttons at the top right) with the magnifier and its name, so it
     * reads as a tool, not one more list; focused, it turns white like a focused tab.
     */
    private void drawSearchTab(Canvas c) {
        RectF r = topRects[SEARCH_SLOT];
        float f = Ui.clamp(topFocus[SEARCH_SLOT].value), s = 1 + 0.05f * f;
        cell.set(r.centerX() - r.width() * s / 2, r.centerY() - r.height() * s / 2 + 6 * k, r.centerX() + r.width() * s / 2, r.centerY() + r.height() * s / 2 - 6 * k);
        float rr = cell.height() / 2;
        tmp.set(cell);
        tmp.offset(0, (4 + 6 * f) * k);
        shadow.setColor(Ui.alpha(0xFF000000, tone(0.1f, 0.3f) + tone(0.14f, 0.2f) * f));
        shadows.draw(c, tmp, rr, SHADOW_BLUR * k, shadow);
        scene.liquid(c, cell, rr, tone(0xFFFFFFFF, SMOKE), tone(0.55f, 0.5f), tone(0.02f, 0.01f), 12 * k, 8 * k, tone(0.6f, 0.45f), 1 - f);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(0xFFFFFFFF, f));
            c.drawRoundRect(cell, rr, rr, fill);
        }
        Paint p = lTabOn;
        int ink = blend(tone(L_INK, 0xEBFFFFFF), L_INK, f);
        float icon = 26 * k, iw = Symbols.width(getContext(), "search", icon), pad = 26 * k;
        float x = r.left + pad;
        Symbols.draw(getContext(), c, "search", x + iw / 2, r.centerY(), icon, ink);
        int was = p.getColor();
        p.setColor(ink);
        c.drawText(Ui.tr("Search"), x + iw + 12 * k, r.centerY() + Ui.halfCap(p), p);
        p.setColor(was);
    }

    private void drawClock(Canvas c) {
        float x = MARGIN * k;
        c.drawText(dateText, x - Ui.leftBearing(lDate, dateText), L_DATE_BASE * k, lDate);
        c.drawText(clockText, x - Ui.leftBearing(lClock, clockText), L_CLOCK_BASE * k, lClock);
        HomeData.Weather wx = data.weather;
        if (!Prefs.weather() || Double.isNaN(wx.temp)) return;
        if (data.weatherAt != weatherLineAt || Prefs.version != weatherLinePrefs || !Ui.language.equals(weatherLineLanguage)) {
            weatherLineAt = data.weatherAt;
            weatherLinePrefs = Prefs.version;
            weatherLineLanguage = Ui.language;
            weatherLine = HomeData.degrees(wx.temp) + "  " + HomeData.condition(wx.code, wx.isDay) + "   "
                    + HomeData.highLow(wx, "  ");
        }
        float size = 40 * k, base = L_WEATHER_BASE * k;
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(getContext(), symbol, size);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(lWeather), size, lWeather.getColor());
        c.drawText(weatherLine, x + sw + 16 * k, base, lWeather);
    }

    /** A slot's card: while the row slides, at its old place moving to the new one (the one coming in fades in). */
    private void drawLightCard(Canvas c, int i) {
        Recs.Pick p = i < visible() ? cards.get(cardAt(i)) : null;
        if (p == null) {
            // Nothing yet while the titles are being fetched (a cold start): the row's shape, in gray (the loading
            // light is on it), instead of a blank screen. Fewer picks than slots (a thin tab) draws no empty card.
            if (cards.isEmpty() && picksOn() && (recs.fetching() || endLoading)) drawLightCard(c, null, cardRects[i], 0, cardShare[i], 1);
            return;
        }
        float t = slide.value;
        RectF base = cardRects[i];
        float alpha = 1;
        if (Math.abs(t) > 0.001f) {
            slotRect(i + t, slideRect);
            base = slideRect;
            if (slidePick >= 0 && i == (t > 0 ? visible() - 1 : 0)) alpha = 1 - Math.min(1, Math.abs(t));   // only a card coming in fades (not a bump or a pull)
        }
        drawLightCard(c, p, base, cardFocus[i].value, cardShare[i], alpha);
    }

    /** While the row slides: the pick that leaves, on its way out past the end of the row, fading. */
    private void drawLeavingCard(Canvas c) {
        float t = slide.value;
        if (Math.abs(t) < 0.001f || slidePick < 0 || slidePick >= cards.size()) return;
        slotRect((t > 0 ? -1 : visible()) + t, slideRect);
        drawLightCard(c, cards.get(slidePick), slideRect, 0, 0, Math.min(1, Math.abs(t)));
    }

    /** The window moved on by `dir` slots: the row starts that far from where it will rest. */
    private void startSlide(int dir) {
        slide.snap(Math.max(-2, Math.min(2, slide.value + dir)));
        slide.target = 0;
        heroDirty = true;
    }

    /** The card rectangle at a fractional slot: between two slots' rectangles; past the ends, a tall card further. */
    private void slotRect(float pos, RectF out) {
        int a = (int) Math.floor(pos);
        float f = pos - a;
        virtualSlot(a, slideA);
        virtualSlot(a + 1, slideB);
        out.set(slideA.left + (slideB.left - slideA.left) * f, slideA.top, slideA.right + (slideB.right - slideA.right) * f, slideA.bottom);
    }

    private void virtualSlot(int slot, RectF out) {
        float tall = L_TALL_W * k, g = L_CARD_GAP * k;
        if (slot < 0) {
            float right = cardRects[0].left - g + (slot + 1) * (tall + g);
            out.set(right - tall, cardRects[0].top, right, cardRects[0].bottom);
        } else if (slot >= VISIBLE) {
            float left = cardRects[VISIBLE - 1].right + g + (slot - VISIBLE) * (tall + g);
            out.set(left, cardRects[0].top, left + tall, cardRects[0].bottom);
        } else {
            out.set(cardRects[slot]);
        }
    }

    /**
     * Recommendation card: the title's photo (already at the focused card size, so it stays sharp), rounded corners and
     * a soft shadow; when focused (v → 1), it grows 5%, rises and lights up its border. Below it, the title (and on the
     * large card, genre · runtime · service), which fade out while the card's menu is open. `alpha` < 1 draws it all
     * through a layer (only while the row slides).
     */
    private void drawLightCard(Canvas c, Recs.Pick p, RectF base, float v, float wideness, float alpha) {
        boolean isWide = wideness > 0.5f;
        int layer = -1;
        if (alpha < 0.999f) {
            if (alpha <= 0.001f) return;
            layer = c.saveLayerAlpha(base.left - 60 * k, base.top - 60 * k, base.right + 60 * k, base.bottom + 150 * k, Math.round(255 * alpha));
        }
        float f = Ui.clamp(v), s = 1 + 0.06f * v;
        float bw = base.width(), bh = base.height(), r0 = 18 * k;
        float cx = base.centerX(), cy = base.centerY() - 12 * k * v;
        cell.set(cx - bw * s / 2, cy - bh * s / 2, cx + bw * s / 2, cy + bh * s / 2);
        float r = r0 * s;
        c.save();
        c.translate(cx, cy);
        c.scale(s, s);
        tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
        liftShadow(c, tmp, r0, f, tone(0.5f, 1), 1);   // lighter by day, as before
        c.restore();
        Backdrop b = p == null ? null : recs.backdrop(p);
        Bitmap img = b == null ? null : (isWide ? b.wide : b.tall);
        if (img != null) {
            float in = imageIn(p.backdrop);
            if (in < 1) drawSkeleton(c, cell, r);
            imageFill.setAlpha(Math.round(255 * in));
            roundImageCover(c, img, isWide ? b.wideShader : b.tallShader, cell, r);
            imageFill.setAlpha(255);
        } else {
            drawSkeleton(c, cell, r);
        }
        if (img != null && (reloadingCards() || endLoading)) {   // the tab's list is being fetched again: the loading light over the old cards
            sweep(c, cell, r, tone(0.3f, 0.12f));
            cardsLoading = true;
        }
        if (p == null) {   // no picks yet: the title's place, as bars
            fill.setShader(null);
            fill.setColor(tone(0xFFDADADF, 0xFF2C2C2E));
            float bh2 = 22 * k;
            tmp.set(base.left, base.bottom + 26 * k, base.left + bw * (isWide ? 0.42f : 0.7f), base.bottom + 26 * k + bh2);
            c.drawRoundRect(tmp, bh2 / 2, bh2 / 2, fill);
            if (isWide) {
                tmp.set(base.left, base.bottom + 64 * k, base.left + bw * 0.26f, base.bottom + 64 * k + bh2 * 0.8f);
                c.drawRoundRect(tmp, bh2 / 2, bh2 / 2, fill);
            }
        }
        if (f > 0.01f) {
            if (lightSheen == null) {   // once, in the unit square; shaderMatrix puts them on each card (no allocation per frame)
                lightSheen = new LinearGradient(0, 0, 0.5f, 1, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                lightRim = new LinearGradient(0, 0, 0, 1, 0xE6FFFFFF, 0x59FFFFFF, Shader.TileMode.CLAMP);
            }
            shaderMatrix.setScale(bw, bh);
            shaderMatrix.postTranslate(-bw / 2, -bh / 2);
            lightSheen.setLocalMatrix(shaderMatrix);
            lightRim.setLocalMatrix(shaderMatrix);
            int alphaRim = Math.round(255 * f);
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            // No sheen over the picture (the white wash read as a pale disc on dark pictures): the rim alone says "focused".
            rim.setShader(lightRim);
            rim.setAlpha(alphaRim);
            rim.setStrokeWidth(2.5f * k / s);
            c.drawRoundRect(tmp, r0, r0, rim);
            rim.setStrokeWidth(2.5f * k);
            rim.setAlpha(255);
            c.restore();
        }
        if (p != null) {
            if (img != null) drawBadges(c, p, s, f);
            if (img != null && Feedback.UP.equals(p.verdict)) drawVerdict(c, s, p.upcoming() ? "bell" : "bookmark", GIVEN);
            else if (img != null && p.fav) drawVerdict(c, s, "heart", HEART);
            // The text under the card fades while its menu is open (the row of buttons takes its place).
            float textA = menuPick == p && menu.value > 0.001f ? 1 - Ui.clamp(menu.value) : 1;
            int titleA = lCardTitle.getAlpha(), metaA = lCardMeta.getAlpha();
            lCardTitle.setAlpha(Math.round(titleA * textA));
            fitPaint.set(lCardTitle);
            c.drawText(TextUtils.ellipsize(p.title, fitPaint, bw, TextUtils.TruncateAt.END).toString(), base.left, base.bottom + 46 * k, lCardTitle);
            lCardTitle.setAlpha(titleA);
            // Genre · runtime · service: always under the large card, and under a small one while it is focused.
            String meta = isWide || f > 0.01f ? cardMeta(p, isWide && tabMixed) : "";
            if (!meta.isEmpty()) {
                fitPaint.set(lCardMeta);
                lCardMeta.setAlpha(Math.round(metaA * textA * (isWide ? 1 : f)));
                drawMeta(c, p, TextUtils.ellipsize(meta, fitPaint, bw, TextUtils.TruncateAt.END).toString(), base.left, base.bottom + 80 * k, lCardMeta);
            }
            lCardMeta.setAlpha(metaA);   // why this pick (p.reason) is on the Info page: three lines under a card was too much
        }
        if (layer >= 0) c.restoreToCount(layer);
    }

    private LinearGradient shimmer;
    private boolean cardsLoading;
    private long loadingSince;   // a card drew its skeleton (or faded its picture in): the cards are redrawn next frame
    private final java.util.LinkedHashMap<String, Long> imageAt = new java.util.LinkedHashMap<String, Long>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Long> e) { return size() > 120; }   // the oldest go, not the cards on screen
    };   // when each card picture first showed: it fades in
    private static final long SHIMMER_MS = 1600, IMAGE_FADE_MS = 320;

    /** A card still waiting for its picture: its color, and a soft light sweeping across the screen over it. */
    private void drawSkeleton(Canvas c, RectF cell, float r) {
        drawSkeleton(c, cell, r, false);
    }

    /** `dark`: the night shade whatever the time (the Info page is black: a light gray would wash it out). */
    private void drawSkeleton(Canvas c, RectF cell, float r, boolean dark) {
        fill.setShader(null);
        fill.setColor(dark ? 0xFF2C2C2E : tone(0xFFDADADF, 0xFF2C2C2E));
        c.drawRoundRect(cell, r, r, fill);
        sweep(c, cell, r, dark ? 0.09f : tone(0.55f, 0.09f));
        cardsLoading = true;
    }

    /** The soft light sweeping across the screen, over `cell`. */
    private void sweep(Canvas c, RectF cell, float r, float alpha) {
        if (shimmer == null) shimmer = new LinearGradient(0, 0, 1, 0, new int[] {0x00FFFFFF, 0xFFFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
        float band = 520 * k, phase = (SystemClock.uptimeMillis() % SHIMMER_MS) / (float) SHIMMER_MS;
        shaderMatrix.setScale(band, 1);
        shaderMatrix.postTranslate(-band + phase * (w + 2 * band) - band / 2, 0);   // one sweep for the whole row
        shimmer.setLocalMatrix(shaderMatrix);
        fill.setShader(shimmer);
        fill.setAlpha(Math.round(255 * alpha));
        c.drawRoundRect(cell, r, r, fill);
        fill.setShader(null);
        fill.setAlpha(255);
    }

    /** 0 → 1 over the first moments a card's picture shows. */
    private float imageIn(String key) {
        long now = SystemClock.uptimeMillis();
        Long at = imageAt.get(key);
        if (at == null) {
            imageAt.put(key, now);
            cardsLoading = true;
            return 0;
        }
        float in = Ui.clamp((now - at) / (float) IMAGE_FADE_MS);
        if (in < 1) cardsLoading = true;
        return in;
    }

    /** On your watchlist: a bookmark top left on the card; on a title not out yet, the bell of your reminder; in the Favorites list, a red heart. */
    private void drawVerdict(Canvas c, float s, String symbol, int color) {
        float h = 34 * k * s, m = 14 * k * s;
        tmp.set(cell.left + m, cell.top + m, cell.left + m + h, cell.top + m + h);
        c.drawRoundRect(tmp, h / 2, h / 2, scorePill);
        Symbols.draw(getContext(), c, symbol, tmp.centerX(), tmp.centerY(), 17 * k * s, color);
    }

    /** "2" to "9": how many of the TV's apps have the title (text made once: nothing is built while drawing). */
    private static final String[] APP_COUNTS = {"", "", "2", "3", "4", "5", "6", "7", "8", "9"};

    /**
     * The badges top right on the card (`cell`), on dark pills: a stack with the number of your apps that have the
     * title (its page asks which), then "★ 7.4" (IMDb's score, TMDB's when IMDb has none); as the card takes the focus
     * (`full`, 0 to 1: a cross-fade, nothing pops) IMDb, TMDB, Rotten Tomatoes left to right, each with its logo.
     */
    private void drawBadges(Canvas c, Recs.Pick p, float s, float full) {
        // One size whatever the card's scale: text that grew with the card re-measured on every frame and jittered.
        float h = 34 * k, pad = 12 * k, m = 14 * k, right = cell.right - m;
        lScore.setTextSize(20 * k);
        if (!p.alts.isEmpty()) {
            String n = APP_COUNTS[Math.min(APP_COUNTS.length - 1, p.alts.size() + 1)];
            float icon = 18 * k, iw = Symbols.width(getContext(), "layers", icon);
            float w = iw + 6 * k + lScore.measureText(n) + 2 * pad;
            tmp.set(right - w, cell.top + m, right, cell.top + m + h);
            c.drawRoundRect(tmp, h / 2, h / 2, scorePill);
            Symbols.draw(getContext(), c, "layers", tmp.left + pad + iw / 2, tmp.centerY(), icon, 0xFFFFFFFF);
            c.drawText(n, tmp.left + pad + iw + 6 * k, tmp.centerY() + Ui.halfCap(lScore), lScore);
            right = tmp.left - 8 * k;
        }
        // The focused card (`full`): IMDb, TMDB, RT with their logos, left to right; the others a star with one score.
        if (full < 0.99f) badge(c, -1, p.starText, right, h, pad, 1 - full);
        if (full > 0.01f) {
            float at = right;
            badge(c, 2, p.tomatoText, at, h, pad, full);
            at -= badgeWidth(2, p.tomatoText, pad);
            badge(c, 0, p.scoreText, at, h, pad, full);
            at -= badgeWidth(0, p.scoreText, pad);
            badge(c, 1, p.imdbText, at, h, pad, full);
        }
    }

    private static final float BADGE_LOGO = 0.8f;   // the logos on the cards, to the info page's

    /** The room a `badge` takes, the gap after it included (0 when empty). */
    private float badgeWidth(int logo, String text, float pad) {
        if (text.isEmpty()) return 0;
        return pad + (logo < 0 ? 0 : logoWidth(logo) * BADGE_LOGO + 7 * k) + lScore.measureText(text) + pad + 8 * k;
    }

    /** One dark pill ending at `right`: rating `logo`'s logo (-1: none) and `text` (none when empty), `a` opaque. */
    private void badge(Canvas c, int logo, String text, float right, float h, float pad, float a) {
        if (text.isEmpty()) return;
        float w = badgeWidth(logo, text, pad) - 8 * k, top = cell.top + 14 * k;
        int pillA = scorePill.getAlpha(), textA = lScore.getAlpha();
        scorePill.setAlpha(Math.round(pillA * a));
        tmp.set(right - w, top, right, top + h);
        c.drawRoundRect(tmp, h / 2, h / 2, scorePill);
        scorePill.setAlpha(pillA);
        float x = right - w + pad, cy = top + h / 2;
        if (logo >= 0) {
            drawLogo(c, logo, x, cy, BADGE_LOGO, a);
            x += logoWidth(logo) * BADGE_LOGO + 7 * k;
        }
        lScore.setAlpha(Math.round(textA * a));
        c.drawText(text, x, cy + Ui.halfCap(lScore), lScore);
        lScore.setAlpha(textA);
    }

    /**
     * The round buttons (Turn off, Free up memory, Wi-Fi and Settings by default): icon-only glass circles (light by day, smoked at
     * night); the focused one turns white with a dark icon (the tvOS focus) and its name appears above it.
     */
    private void drawLightButtons(Canvas c) {
        applyTone();
        for (int i = 0; i < lightButtons.size(); i++) {
            HomeApps.Item it = lightButtons.get(i);
            drawRoundButton(c, it.symbol, it.label, topRects[TABS + i], Ui.clamp(topFocus[TABS + i].value), Ui.clamp(topFocus[TABS + i].value), 27 * k, true);
            if (it.kind == HomeApps.DOWNLOADS) drawQueueRing(c, topRects[TABS + i], Ui.clamp(topFocus[TABS + i].value));
            if (it.kind == HomeApps.NOTICES && !nCount.isEmpty()) drawBadge(c, topRects[TABS + i], Ui.clamp(topFocus[TABS + i].value), nCount, 0xFFFF453A, 0xFFFFFFFF);
        }
    }

    /** All the downloads as a ring around their button, and how many there are when more than one. */
    private void drawQueueRing(Canvas c, RectF r, float f) {
        float cx = r.centerX(), cy = r.centerY(), rad = r.width() / 2 * (1 + 0.1f * f) + 7 * k;
        rim.setShader(null);
        rim.setStrokeWidth(5 * k);
        rim.setColor(Ui.alpha(tone(L_INK, WHITE), 0.22f));
        c.drawCircle(cx, cy, rad, rim);
        if (qOverall > 0) {
            rim.setColor(Q_COLORS[Downloads.DOWNLOADING]);
            tmp.set(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(tmp, -90, 3.6f * qOverall, false, rim);
        }
        rim.setStrokeWidth(2.5f * k);
        if (!qCount.isEmpty()) drawBadge(c, r, f, qCount, Q_COLORS[Downloads.DOWNLOADING], 0xFF04220D);
    }

    /** A count on a round button's top right corner. */
    private void drawBadge(Canvas c, RectF r, float f, String count, int color, int ink) {
        if (dMeta == null) return;
        float rad = r.width() / 2 * (1 + 0.1f * f) + 7 * k, bx = r.centerX() + rad * 0.74f, by = r.centerY() - rad * 0.74f;
        fill.setShader(null);
        fill.setColor(color);
        c.drawCircle(bx, by, 15 * k, fill);
        dMeta.setColor(ink);
        c.drawText(count, bx - dMeta.measureText(count) / 2, by + Ui.halfCap(dMeta), dMeta);
    }

    /** One icon-only glass circle (`r`), focused by `f`, its name under it while focused. */
    /**
     * The focus ring: a crisp white stroke a few pixels outside the focused tile, as Google TV, Netflix and Fire TV draw
     * theirs, so where you are reads at a glance from the sofa (the growth, the shadow and the thin rim alone didn't:
     * "I had to move to find the focus"). A dark hairline outside the stroke keeps it visible over a light tile or the
     * platter's glass. No glow: a blurred fill laid over the tile fogged it. `f` is the focus (0 to 1); `r` the tile's
     * corner radius. Allocates nothing.
     */
    private void drawFocusRing(Canvas c, RectF tile, float r, float f) {
        if (f < 0.01f) return;
        float gap = 4 * k, width = 3.5f * k, out = gap + width / 2;
        tmp.set(tile.left - out, tile.top - out, tile.right + out, tile.bottom + out);
        float rr = r + out;
        rim.setShader(null);
        rim.setColor(Ui.alpha(0xFF000000, 0.35f * f));
        rim.setStrokeWidth(width + 2 * k);   // the hairline, on both sides of the stroke
        c.drawRoundRect(tmp, rr, rr, rim);
        rim.setColor(Ui.alpha(0xFFFFFFFF, 0.96f * f));
        rim.setStrokeWidth(width);
        c.drawRoundRect(tmp, rr, rr, rim);
        rim.setStrokeWidth(2.5f * k);
    }

    private void drawRoundButton(Canvas c, String symbol, String label, RectF r, float f, float symbolSize) {
        drawRoundButton(c, symbol, label, r, f, f, symbolSize, false);
    }

    /**
     * `f` lights the button, `labelF` its label under it: a lit button next to a focused one shows no label (the two
     * overlapped). `above`: the label over the button, for the home screen's top buttons (under them it ran into a long tab name).
     */
    private void drawRoundButton(Canvas c, String symbol, String label, RectF r, float f, float labelF, float symbolSize, boolean above) {
        float s = 1 + 0.1f * f, rad = r.width() / 2 * s;
        cell.set(r.centerX() - rad, r.centerY() - rad, r.centerX() + rad, r.centerY() + rad);
        tmp.set(cell);
        tmp.offset(0, (6 + 8 * f) * k);
        shadow.setColor(Ui.alpha(0xFF000000, tone(0.1f, 0.3f) + tone(0.14f, 0.2f) * f));
        shadows.draw(c, tmp, rad, SHADOW_BLUR * k, shadow);
        scene.liquid(c, cell, rad, tone(0xFFFFFFFF, SMOKE), tone(0.55f, 0.5f), tone(0.02f, 0.01f), 12 * k, 8 * k,
                tone(0.6f, 0.45f), 1 - f);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(0xFFFFFFFF, f));
            c.drawCircle(cell.centerX(), cell.centerY(), rad, fill);
        }
        Symbols.draw(getContext(), c, symbol, cell.centerX(), cell.centerY(), symbolSize * s,
                blend(tone(L_INK, 0xEBFFFFFF), L_INK, f));
        if (labelF > 0.01f) {
            float half = lTip.measureText(label) / 2;
            float x = Math.max(MARGIN * k + half, Math.min(r.centerX(), CONTENT_R * k - half));
            lTip.setAlpha(Math.round(255 * labelF));
            c.drawText(label, x, above ? r.top - (18 + 4 * f) * k : r.bottom + (40 + 4 * f) * k, lTip);
        }
    }

    private boolean moveLight(int dx, int dy) {
        if (pulling) unpull();   // any move lets go of the row's end (Right there pulls again)
        switch (zone) {
            case Z_SHELF:
                // Up from an empty shelf too: move()'s older zones (the hero, the corner capsule) aren't drawn any more.
                if (dy >= 0) return false;
                if (cards.isEmpty()) {
                    if (!picksOn() && lightButtons.isEmpty()) return true;   // no tabs and no buttons above
                    zone = Z_TOP;
                    topIndex = picksOn() ? tab : TABS;
                } else {
                    zone = Z_CARDS;
                    if (!cardHeld) cardIndex = cardAt(nearest(cardRects, visible(), shelf.isEmpty() ? w / 2f : tileRects[shelfIndex].centerX()));
                }
                break;
            case Z_CARDS:
                if (dx != 0) {
                    int n = cards.size(), slot = slotOf(cardIndex), v = visible();
                    if (dx > 0) {   // past the last slot the window moves on (the row slides); the row's end gives a little
                        if (cardIndex >= n - 1) { if (!pull()) bump(1); }
                        else if (slot < v - 1) cardIndex++;
                        else { slidePick = cardStart; cardStart++; cardIndex++; startSlide(1); }
                    } else {
                        if (cardIndex <= 0) bump(-1);
                        else if (slot > 0) cardIndex--;
                        else { slidePick = cardStart + v - 1; cardStart--; cardIndex--; startSlide(-1); }
                    }
                    rowMoved();
                    heroDirty = true;   // the slots may show other picks now
                } else if (dy < 0) {
                    cardHeld = true;
                    zone = Z_TOP;
                    topIndex = tab;     // as on Apple TV: moving up to the tabs focuses the selected tab
                } else {
                    zone = Z_SHELF;
                    cardHeld = true;
                    // the first card is wide, so its center sits over the third app: it goes to the first one
                    if (!shelf.isEmpty() && !appHeld) shelfIndex = slotOf(cardIndex) == 0 ? 0 : nearest(tileRects, tileRects.length, cardRects[slotOf(cardIndex)].centerX());
                    appHeld = true;
                }
                break;
            case Z_TOP:
                if (dx != 0) {
                    // Two loops: the magnifier and the tabs (0..nTabs-1), and the corner buttons (TABS..). After the last tab
                    // comes the magnifier again; Up and Down go from one loop to the other.
                    int next = topRow(topIndex, dx);
                    if (next == topIndex) return true;
                    topIndex = next;
                    if (topIndex < TABS) selectTab(topIndex);   // like Apple TV tabs: focusing a tab selects it
                } else if (dy > 0) {
                    if (picksOn() && topIndex >= TABS && topIndex != SEARCH_SLOT) {
                        topIndex = tab;   // the corner buttons sit over the tabs: down reaches the selected one, then its cards
                    } else if (picksOn() && !cards.isEmpty()) {
                        zone = Z_CARDS;
                        if (!cardHeld) cardIndex = cardAt(0);
                    } else {
                        zone = Z_SHELF;
                    }
                } else if ((topIndex < TABS || topIndex == SEARCH_SLOT) && !lightButtons.isEmpty()) {
                    topIndex = TABS;   // up from the tabs reaches the corner buttons without walking the row
                } else {
                    return true;
                }
                break;
            default:
                return false;
        }
        retarget(false);
        click.move();
        return true;
    }

    /** The slot `dx` steps from `at` in its own loop: the magnifier and the tabs, or the corner buttons. */
    private int topRow(int at, int dx) {
        if (at != SEARCH_SLOT && at >= TABS) return TABS + wrap(at - TABS, dx, lightButtons.size());
        int pos = wrap(at == SEARCH_SLOT ? 0 : at + 1, dx, 1 + nTabs());
        return pos == 0 ? SEARCH_SLOT : pos - 1;
    }

    /** The index `dx` steps from `index` along a row of `n` that wraps: past the last comes the first, before the first the last. */
    private static int wrap(int index, int dx, int n) {
        return n <= 0 ? 0 : ((index + dx) % n + n) % n;
    }

    private static int nearest(RectF[] rects, int count, float x) {
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        for (int i = 0; i < Math.min(count, rects.length); i++) {
            float d = Math.abs(rects[i].centerX() - x);
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }

    // MARK: - Continue Watching: the row under the shelf (Watching), reached with ↓ from the shelf

    /** The row's cards from the store (the sessions and Stremio's library); the same entries keep their texts and pictures. */
    private void updateWatching() {
        List<Watching.Entry> list = watching.list();
        boolean same = list.size() == watchItems.size();
        for (int i = 0; same && i < list.size(); i++) same = list.get(i) == watchItems.get(i);
        if (same) return;
        watchItems = list;
        if (watchFocus.length != list.size()) {
            watchFocus = new Spring[list.size()];
            watchRects = new RectF[list.size()];
            for (int i = 0; i < watchFocus.length; i++) {
                watchFocus[i] = new Spring(0.3f, 0.82f, 0);
                watchRects[i] = new RectF();
            }
        }
        watchIndex = Math.max(0, Math.min(watchIndex, list.size() - 1));
        layoutWatch();
        if (list.isEmpty() && zone == Z_WATCH) closeWatch();
        retarget(true);
        watchDirty = true;
        spoken.focusMoved();
    }

    private void layoutWatch() {
        float left = MARGIN * k, top = W_TOP * k, cw = W_W * k, ch = W_H * k, gap = W_GAP * k;
        for (int i = 0; i < watchRects.length; i++) {
            float x = left + i * (cw + gap);
            watchRects[i].set(x, top, x + cw, top + ch);
            snap(watchRects[i]);
        }
        watchFirst = Math.max(0, Math.min(watchFirst, Math.max(0, watchItems.size() - W_VISIBLE)));
        watchScroll.snap(-watchFirst * (cw + gap));
        if (wTitle != null) for (Watching.Entry e : watchItems) watchText(e);
        watchDirty = true;
    }

    /** The two lines under a card, made once: the title (or the app, when it gave none); app · episode · time left. */
    private void watchText(Watching.Entry e) {
        fitPaint.set(wTitle);
        e.line1 = TextUtils.ellipsize(e.shownTitle(), fitPaint, W_W * k, TextUtils.TruncateAt.END).toString();
        StringBuilder s = new StringBuilder();
        boolean named = (e.title != null && !e.title.isEmpty()) || (e.pickTitle != null && !e.pickTitle.isEmpty());
        if (named) s.append(e.app);
        if (e.subtitle != null && !e.subtitle.isEmpty()) {
            if (s.length() > 0) s.append(" · ");
            s.append(e.subtitle);
        }
        String time = "";
        if (e.duration > 0) time = span(e.duration - e.position, true);
        else if (e.position > 0) time = span(e.position, false);
        if (!time.isEmpty()) {
            if (s.length() > 0) s.append(" · ");
            s.append(time);
        }
        fitPaint.set(wMeta);
        e.line2 = TextUtils.ellipsize(s, fitPaint, W_W * k, TextUtils.TruncateAt.END).toString();
    }

    /** "12 min left", "1 h 39 min left"; or, with no length known, "46 min in". */
    private static String span(long ms, boolean left) {
        long minutes = Math.max(1, Math.round(ms / 60000.0)), h = minutes / 60, m = minutes % 60;
        if (h == 0) return left ? Ui.trf("{n} min left", "n", minutes) : Ui.trf("{n} min in", "n", minutes);
        if (left) return m == 0 ? Ui.trf("{h} h left", "h", h) : Ui.trf("{h} h {m} min left", "h", h, "m", m);
        return m == 0 ? Ui.trf("{h} h in", "h", h) : Ui.trf("{h} h {m} min in", "h", h, "m", m);
    }

    /** Scrolls the row so the focused card shows (W_VISIBLE at a time; the next one peeks in at the edge). */
    private void revealWatch(boolean snap) {
        int n = watchItems.size();
        int first = Math.max(0, Math.min(Math.max(watchFirst, watchIndex - W_VISIBLE + 1), Math.min(watchIndex, Math.max(0, n - W_VISIBLE))));
        watchFirst = first;
        watchScroll.target = -first * (W_W + W_GAP) * k;
        if (snap) watchScroll.snap(watchScroll.target);
    }

    /** A card's place on screen (the row scrolled and lifted), for the opening animation and TalkBack. */
    private RectF watchRect(int i) {
        tmp.set(watchRects[i]);
        tmp.offset(watchScroll.value, watchLayer.getTranslationY());
        return tmp;
    }

    private int nearestWatch(float x) {
        int best = watchFirst;
        float bestDistance = Float.MAX_VALUE;
        for (int i = watchFirst; i < Math.min(watchRects.length, watchFirst + W_VISIBLE); i++) {
            float d = Math.abs(watchRects[i].centerX() + watchScroll.value - x);
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return Math.max(0, Math.min(watchItems.size() - 1, best));
    }

    private void openWatch() {
        if (watchItems.isEmpty()) return;
        float x = zone == Z_DRAWER && drawerIndex < drawerRects.length ? drawerRects[drawerIndex].centerX()
                : !shelf.isEmpty() && shelfIndex < tileRects.length ? tileRects[shelfIndex].centerX() : w / 2f;
        peekOpen = true;
        peek.target = 1;
        zone = Z_WATCH;
        watchIndex = nearestWatch(x);
        for (int i = 0; i < watchFocus.length; i++) watchFocus[i].snap(i == watchIndex ? 1 : 0);
        watchDirty = true;
        motionDirty = true;
    }

    private void closeWatch() {
        peekOpen = false;
        peek.target = 0;
        zone = Z_SHELF;
        for (Spring f : watchFocus) f.snap(0);
        if (!shelf.isEmpty() && !appHeld && watchIndex < watchRects.length) shelfIndex = nearest(tileRects, watchRects[watchIndex].centerX() + watchScroll.value);
        motionDirty = true;
    }

    /** OK on a card: the title's page in its app (the app resumes it), or the app itself when there is no page to open. */
    private void openWatchEntry(Watching.Entry e, RectF r) {
        click.open();
        if (e.jellyfin != 0) {
            launchJellyfin(e.mediaId, e.title, r);
            return;
        }
        Recs.Pick p = e.pick();
        if (p != null) Watching.launched(getContext(), p, e.pkg, e.uri);   // the session that follows is this title again
        HomeApps.Item it = HomeApps.app(e.pkg, e.app, e.uri);
        boolean opened = HomeApps.open(activity, it, this, Math.round(r.left), Math.round(r.top), Math.round(r.width()), Math.round(r.height()));
        if (!opened) showToast(Ui.trf("Couldn't open {app}.", "app", e.app), NOTE_ERROR);
    }

    /** The shelf's item for an app, when it is there with its logo and brand colors (the nameless card borrows its look). */
    private HomeApps.Item shelfItem(String pkg) {
        for (HomeApps.Item it : shelf) {
            if (pkg.equals(it.pkg) && it.logo != null && TILE_STYLE.containsKey(it.key)) return it;
        }
        return null;
    }

    private boolean canRemoveWatch() {
        return !covered() && zone == Z_WATCH && watchIndex < watchItems.size();
    }

    /** Hold OK on a card: one pill above it, to take it off the row. */
    private void openWatchMenu() {
        okHeld = true;
        handler.removeCallbacks(holdStart);
        holdArmed = false;
        menuEntry = watchItems.get(watchIndex);
        menuActions.clear();
        menuActions.add(REMOVE_WATCH);
        menuPills = WATCH_MENU;
        RectF r = watchRect(watchIndex);
        r.offset(0, 6 * k);   // openMenu lifts the card 6 px (the picks' focus); this row's cards rise 6 px of their own
        openMenu(null, r);
    }

    private void removeWatch(Watching.Entry e) {
        watching.hide(e);
        showToast(Ui.trf("Removed from Continue Watching: {title}", "title", e.shownTitle()), NOTE_DONE);
        updateWatching();
    }

    /** An app's tile (logo on its brand color, or its banner) for a card the app gave no picture for; built off the UI thread. */
    private HomeApps.Item watchTile(Watching.Entry e) {
        if (watchTiles.containsKey(e.pkg)) return watchTiles.get(e.pkg);
        watchTiles.put(e.pkg, null);
        final String pkg = e.pkg, label = e.app;
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            final HomeApps.Item built = HomeApps.serviceByPackage(c, pkg, label);
            handler.post(() -> {
                watchTiles.put(pkg, built);
                watchDirty = true;
                wake();
            });
        });
        return null;
    }

    private void drawWatch(Canvas c) {
        if (watchItems.isEmpty() || wTitle == null) return;
        rowTitle.setColor(tone(L_DIM, 0xB3FFFFFF));
        c.drawText(Ui.tr("Continue Watching"), (MARGIN + 4) * k, W_TITLE_BASE * k, rowTitle);
        int top = -1;
        for (int i = 0; i < watchItems.size(); i++) if (watchFocus[i].value > 0.02f && (top < 0 || watchFocus[i].value > watchFocus[top].value)) top = i;
        float dx = watchScroll.value;
        c.save();
        c.translate(dx, 0);
        for (int i = 0; i < watchItems.size(); i++) if (i != top) drawWatchCard(c, i, dx);
        if (top >= 0) drawWatchCard(c, top, dx);
        c.restore();
    }

    /**
     * One card: the picture the app gave (else the TMDB title's it was opened as, else the app's tile), a progress bar
     * over a soft shade at the foot when the length is known, the thin bright rim when focused; under it the title and
     * app · episode · time left.
     */
    private void drawWatchCard(Canvas c, int i, float dx) {
        Watching.Entry e = watchItems.get(i);
        RectF base = watchRects[i];
        if (base.right + dx < -40 * k || base.left + dx > w + 40 * k) return;
        float f = Ui.clamp(watchFocus[i].value), s = 1 + 0.07f * f;
        float cx = base.centerX(), cy = base.centerY() - 6 * k * f;
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = W_RADIUS * k * s;
        tmp.set(cell);
        tmp.offset(0, (10 + 14 * f) * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, tone(0.14f, 0.32f) + tone(0.2f, 0.28f) * f));
        shadows.draw(c, tmp, r, DEEP_BLUR * k, shadowDeep);
        Bitmap img = null;
        BitmapShader sh = null;
        Watching.Art art = watching.art(e);
        if (art != null) {
            img = art.bitmap;
            sh = art.shader;
        } else {
            Recs.Pick p = e.pick();
            Recs.Thumb t = p != null && p.backdrop != null ? recs.thumb(p) : null;
            if (t != null) {
                img = t.bitmap;
                sh = t.shader;
            } else {
                HomeApps.Item it = watchTile(e);
                if (it != null && it.tile != null) {
                    img = it.tile;
                    sh = it.tileShader;
                }
            }
        }
        HomeApps.Item branded = img == null ? shelfItem(e.pkg) : null;
        if (branded != null) {   // no picture at all: the app's icon as the shelf draws it (its brand colors and logo), not its banner
            int[] style = TILE_STYLE.get(branded.key);
            float bw = base.width(), bh = base.height();
            LinearGradient g = watchGradients.get(e.pkg);
            if (g == null) {
                g = new LinearGradient(0, -bh / 2, 0, bh / 2, style[0], style[1], Shader.TileMode.CLAMP);
                watchGradients.put(e.pkg, g);
            }
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            tileFill.setShader(g);
            c.drawRoundRect(tmp, W_RADIUS * k, W_RADIUS * k, tileFill);
            tileFill.setShader(null);
            Bitmap logo = style[2] == 2 && branded.logoDark != null ? branded.logoDark : branded.logo;
            float scale = Math.min(bw * 0.46f / logo.getWidth(), bh * 0.34f / logo.getHeight());
            float lw = logo.getWidth() * scale, lh = logo.getHeight() * scale;
            tmp.set(-lw / 2, -lh / 2, lw / 2, lh / 2);
            bitmapPaint.setColorFilter(style[2] == 1 ? whiteLogo : null);
            c.drawBitmap(logo, null, tmp, bitmapPaint);
            bitmapPaint.setColorFilter(null);
            c.restore();
        } else if (img != null) {
            roundImageCover(c, img, sh, cell, r);
        } else {
            fill.setShader(null);
            fill.setColor(tone(0xFFDADADF, 0xFF2C2C2E));
            c.drawRoundRect(cell, r, r, fill);
        }
        if (e.duration > 0) {
            if (wScrim == null) wScrim = new LinearGradient(0, 0, 0, 1, 0x00000000, 0x80000000, Shader.TileMode.CLAMP);
            float band = cell.height() * 0.42f;
            shaderMatrix.setScale(1, band);
            shaderMatrix.postTranslate(0, cell.bottom - band);
            wScrim.setLocalMatrix(shaderMatrix);
            fill.setShader(wScrim);
            c.drawRoundRect(cell, r, r, fill);
            fill.setShader(null);
            float m = 16 * k * s, bh = 5 * k * s, bw = cell.width() - 2 * m, by = cell.bottom - m - bh;
            fill.setColor(0x66FFFFFF);
            tmp.set(cell.left + m, by, cell.left + m + bw, by + bh);
            c.drawRoundRect(tmp, bh / 2, bh / 2, fill);
            float frac = Ui.clamp((float) ((double) e.position / e.duration));
            if (frac > 0.005f) {
                fill.setColor(0xF7FFFFFF);
                tmp.right = tmp.left + Math.max(bh, bw * frac);
                c.drawRoundRect(tmp, bh / 2, bh / 2, fill);
            }
        }
        border.setColor(tone(0x14000000, 0x14FFFFFF));
        c.drawRoundRect(cell, r, r, border);
        drawFocusRing(c, cell, r, f);
        float textA = menuEntry == e && menu.value > 0.001f ? 1 - Ui.clamp(menu.value) : 1;
        if (e.line1 == null) watchText(e);
        wTitle.setColor(Ui.alpha(tone(L_INK, WHITE), textA));
        c.drawText(e.line1, base.left, base.bottom + 44 * k, wTitle);
        if (!e.line2.isEmpty()) {
            wMeta.setColor(Ui.alpha(tone(L_DIM, 0xB3FFFFFF), textA));
            c.drawText(e.line2, base.left, base.bottom + 78 * k, wMeta);
        }
    }

    // MARK: - Helpers

    /** Rounds a shape's edges to whole pixels (crisp at rest; a scale animation moves them again). */
    private static void snap(RectF r) {
        r.set(Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom));
    }

    private static float smoothstep(float e0, float e1, float x) {
        float t = Ui.clamp((x - e0) / (e1 - e0));
        return t * t * (3 - 2 * t);
    }

    private static int blend(int a, int b, float f) {
        int aa = a >>> 24, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = b >>> 24, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return (Math.round(aa + (ba - aa) * f) << 24) | (Math.round(ar + (br - ar) * f) << 16)
                | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }
}
