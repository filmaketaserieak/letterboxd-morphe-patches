package app.template.extension.trakt;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Toast;

import androidx.fragment.app.Fragment;

import app.template.extension.settings.Prefs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Trakt sync" — marks a film watched on Trakt when it flips from unwatched to watched on its
 * Letterboxd page (the eye, or a log saved from that page). Injected at the top of
 * {@code FilmHeaderFragment.onViewCreated}.
 *
 * <p>While a film page is on screen a once-a-second poll reads the film's viewing relationship from
 * {@code FilmViewModel} (the same reflection path "Hide ratings until watched" uses). The last state
 * seen for each film is remembered for the life of the process, so a log saved on a screen layered
 * over the film page is still noticed when that page comes back. Only an observed
 * unwatched-to-watched change syncs: opening a film you already watched never writes to Trakt.
 *
 * <p>Each sync is written to a small on-disk queue first, stamped with the moment it was noticed,
 * and removed only after Trakt accepts it. A film logged in a cinema with no signal goes out the next
 * time a film page is opened with a connection.
 */
public final class TraktSync {
    private static final long POLL_MS = 1000L;
    /** A false-to-true change this soon after first seeing a film is Letterboxd finishing its load. */
    private static final long LOAD_GRACE_MS = 2500L;
    private static final long DUPLICATE_WINDOW_MS = 30_000L;
    private static final int MAX_REMEMBERED = 256;
    private static final int MAX_PENDING = 50;
    private static final long REFRESH_MARGIN_SECONDS = 7L * 24 * 3600;

    private static final String QUEUE = "morphe_trakt_pending";
    private static final String QUEUE_KEY = "movies";

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    /** Held across the network call; queue edits use the class monitor and stay short. */
    private static final Object FLUSH = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class Seen {
        final boolean watched;
        final long since;

        Seen(boolean watched, long since) {
            this.watched = watched;
            this.since = since;
        }
    }

    // Main thread only.
    private static final Map<String, Seen> LAST = new LinkedHashMap<String, Seen>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Seen> eldest) {
            return size() > MAX_REMEMBERED;
        }
    };
    private static final Map<String, Long> RECENT_SYNCS = new LinkedHashMap<>();

    private static Method mGetViewModel, mGetFilm, mGetRelationship, mGetValue, mGetWatched;
    private static boolean available;

    private TraktSync() {}

    public static void markAvailable() {
        available = true;
    }

    public static boolean available() {
        return available;
    }

    /** True once a Trakt account is connected on this device. */
    public static boolean connected(Context context) {
        return TraktStore.get(context) != null;
    }

    // --- hook ------------------------------------------------------------------

    public static void attach(Fragment fragment) {
        try {
            if (!Prefs.getBoolean(Prefs.KEY_TRAKT_SYNC, true)) return;
            Context context = fragment.getContext();
            View view = fragment.getView();
            if (context == null || view == null || !connected(context)) return;
            new Watcher(fragment, view).start();
            flushLater(context.getApplicationContext());
        } catch (Throwable ignored) {
        }
    }

    /** Polls one film page's view model while its view is on screen. */
    private static final class Watcher implements Runnable, View.OnAttachStateChangeListener {
        private final WeakReference<Fragment> fragment;
        private final View view;
        private boolean running;

        Watcher(Fragment fragment, View view) {
            this.fragment = new WeakReference<>(fragment);
            this.view = view;
        }

        void start() {
            view.addOnAttachStateChangeListener(this);
            if (view.isAttachedToWindow()) onViewAttachedToWindow(view);
        }

        @Override public void onViewAttachedToWindow(View v) {
            if (running) return;
            running = true;
            MAIN.post(this);
        }

        @Override public void onViewDetachedFromWindow(View v) {
            running = false;
            MAIN.removeCallbacks(this);
        }

        @Override public void run() {
            if (!running) return;
            Fragment f = fragment.get();
            if (f == null || f.getView() != view) {
                running = false;
                view.removeOnAttachStateChangeListener(this);
                return;
            }
            try {
                observe(f);
            } catch (Throwable ignored) {
            }
            MAIN.postDelayed(this, POLL_MS);
        }
    }

    private static void observe(Fragment fragment) throws Exception {
        Object model = viewModel(fragment);
        if (model == null) return;
        Object film = read(model, "getFilm");
        Object relationship = read(model, "getMemberRelationship");
        if (film == null || relationship == null) return; // still loading

        Object id = call(film, "getId");
        if (mGetWatched == null) mGetWatched = relationship.getClass().getMethod("getWatched");
        Object watched = mGetWatched.invoke(relationship);
        if (!(id instanceof String) || !(watched instanceof Boolean)) return;

        long now = System.currentTimeMillis();
        boolean isWatched = (Boolean) watched;
        Seen before = LAST.get(id);
        if (before == null) {
            LAST.put((String) id, new Seen(isWatched, now));
            return;
        }
        if (before.watched == isWatched) return;
        LAST.put((String) id, new Seen(isWatched, before.since));
        if (isWatched && now - before.since >= LOAD_GRACE_MS) {
            Context context = fragment.getContext();
            if (context != null) markWatched(context.getApplicationContext(), film, (String) id, now);
        }
    }

    // --- view model reflection ---------------------------------------------------

    private static Object viewModel(Fragment fragment) throws Exception {
        Class<?> type = fragment.getClass();
        if (mGetViewModel == null) {
            try {
                mGetViewModel = type.getMethod("access$getViewModel", type);
            } catch (NoSuchMethodException staticAccessorMissing) {
                mGetViewModel = type.getDeclaredMethod("getViewModel");
                mGetViewModel.setAccessible(true);
            }
        }
        return java.lang.reflect.Modifier.isStatic(mGetViewModel.getModifiers())
                ? mGetViewModel.invoke(null, fragment) : mGetViewModel.invoke(fragment);
    }

    /** Value of a {@code StateFlow} getter on the view model. */
    private static Object read(Object model, String getter) throws Exception {
        Method method;
        if ("getFilm".equals(getter)) {
            if (mGetFilm == null) mGetFilm = model.getClass().getMethod(getter);
            method = mGetFilm;
        } else {
            if (mGetRelationship == null) mGetRelationship = model.getClass().getMethod(getter);
            method = mGetRelationship;
        }
        Object flow = method.invoke(model);
        if (flow == null) return null;
        if (mGetValue == null) mGetValue = flow.getClass().getMethod("getValue");
        return mGetValue.invoke(flow);
    }

    private static Object call(Object target, String name) {
        if (target == null) return null;
        try {
            return target.getClass().getMethod(name).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // --- syncing ---------------------------------------------------------------

    private static void markWatched(Context app, Object film, String filmId, long now) {
        Long last = RECENT_SYNCS.get(filmId);
        if (last != null && now - last < DUPLICATE_WINDOW_MS) return;
        RECENT_SYNCS.put(filmId, now);
        if (RECENT_SYNCS.size() > 32) RECENT_SYNCS.remove(RECENT_SYNCS.keySet().iterator().next());

        String tmdb = null, imdb = null;
        Object links = call(film, "getLinks");
        if (links instanceof Iterable) {
            for (Object link : (Iterable<?>) links) {
                Object type = call(link, "getType");
                String kind = type == null ? "" : type.getClass().getSimpleName();
                Object url = call(link, "getUrl");
                String text = url == null ? null : url.toString();
                if ("Imdb".equals(kind)) {
                    Object linkId = call(link, "getId");
                    imdb = linkId instanceof String && ((String) linkId).matches("tt[0-9]{5,15}")
                            ? (String) linkId : TraktPayload.imdbId(text);
                } else if ("Tmdb".equals(kind)) {
                    tmdb = TraktPayload.tmdbId(text);
                }
            }
        }
        Object name = call(film, "getName");
        Object year = call(film, "getReleaseYear");
        JSONObject movie;
        try {
            movie = TraktPayload.movie(tmdb, imdb, name instanceof String ? (String) name : null,
                    year instanceof Integer ? (Integer) year : 0, TraktPayload.watchedAt(now));
        } catch (Exception e) {
            return;
        }
        if (movie == null) return;

        final String title = name instanceof String ? (String) name : "Film";
        enqueue(app, movie);
        IO.execute(() -> {
            Outcome outcome = flush(app);
            toast(app, outcome == Outcome.SENT ? "Marked “" + title + "” watched on Trakt"
                    : outcome == Outcome.RETRY ? "Trakt unreachable — will retry" : null);
        });
    }

    private static void flushLater(Context app) {
        IO.execute(() -> {
            if (pending(app).length() > 0 && flush(app) == Outcome.SENT) {
                toast(app, "Sent your pending watches to Trakt");
            }
        });
    }

    private enum Outcome { SENT, RETRY, NOTHING }

    /** Sends everything queued. Runs on {@link #IO}. */
    private static Outcome flush(Context app) {
        synchronized (FLUSH) {
            try {
                JSONArray movies = pending(app);
                int sending = movies.length();
                if (sending == 0) return Outcome.NOTHING;
                TraktStore.Credentials credentials = TraktStore.get(app);
                if (credentials == null) return Outcome.NOTHING;

                credentials = fresh(app, credentials, false);
                TraktClient.Response response = TraktClient.addHistory(credentials.clientId,
                        credentials.accessToken, TraktPayload.history(movies));
                if (response.status == 401) {
                    credentials = fresh(app, credentials, true);
                    if (credentials == null) return Outcome.RETRY;
                    response = TraktClient.addHistory(credentials.clientId, credentials.accessToken,
                            TraktPayload.history(movies));
                }
                if (response.ok()) {
                    // Films Trakt couldn't match will never match; don't keep retrying them.
                    dropFirst(app, sending);
                    return Outcome.SENT;
                }
                // A request Trakt rejects as malformed or unprocessable would fail forever.
                if (response.status == 400 || response.status == 404 || response.status == 422) {
                    dropFirst(app, sending);
                    return Outcome.NOTHING;
                }
                return Outcome.RETRY;
            } catch (Throwable e) {
                return Outcome.RETRY;
            }
        }
    }

    /** Renews the access token when it is close to expiry (or {@code force}d after a 401). */
    private static TraktStore.Credentials fresh(Context app, TraktStore.Credentials credentials, boolean force) {
        if (!force && !credentials.expiresWithin(REFRESH_MARGIN_SECONDS)) return credentials;
        try {
            TraktClient.Token token = TraktClient.refresh(credentials.clientId, credentials.clientSecret,
                    credentials.refreshToken);
            TraktStore.Credentials renewed = credentials.withToken(token);
            TraktStore.save(app, renewed);
            return renewed;
        } catch (Exception failed) {
            // A token that merely hasn't expired yet still works; only a forced refresh gives up.
            return force ? null : credentials;
        }
    }

    // --- pending queue -----------------------------------------------------------

    private static SharedPreferences queue(Context app) {
        return app.getSharedPreferences(QUEUE, Context.MODE_PRIVATE);
    }

    private static synchronized JSONArray pending(Context app) {
        try {
            return new JSONArray(queue(app).getString(QUEUE_KEY, "[]"));
        } catch (Exception corrupt) {
            return new JSONArray();
        }
    }

    private static synchronized void enqueue(Context app, JSONObject movie) {
        JSONArray all = pending(app);
        JSONArray kept = new JSONArray();
        int from = Math.max(0, all.length() - (MAX_PENDING - 1));
        for (int i = from; i < all.length(); i++) kept.put(all.opt(i));
        kept.put(movie);
        queue(app).edit().putString(QUEUE_KEY, kept.toString()).commit();
    }

    /** Removes the oldest {@code count} entries; anything queued meanwhile stays. */
    private static synchronized void dropFirst(Context app, int count) {
        JSONArray all = pending(app);
        JSONArray rest = new JSONArray();
        for (int i = count; i < all.length(); i++) rest.put(all.opt(i));
        SharedPreferences.Editor edit = queue(app).edit();
        if (rest.length() == 0) edit.remove(QUEUE_KEY);
        else edit.putString(QUEUE_KEY, rest.toString());
        edit.commit();
    }

    private static synchronized void clearPending(Context app) {
        queue(app).edit().remove(QUEUE_KEY).commit();
    }

    /** Number of watches still waiting to reach Trakt. */
    public static int pendingCount(Context app) {
        return pending(app.getApplicationContext()).length();
    }

    /** Called when the account is disconnected or all Morphe data is reset. */
    public static void reset(Context context) {
        Context app = context.getApplicationContext();
        TraktStore.remove(app);
        clearPending(app);
    }

    private static void toast(Context app, String message) {
        if (message == null) return;
        MAIN.post(() -> Toast.makeText(app, message, Toast.LENGTH_SHORT).show());
    }
}
