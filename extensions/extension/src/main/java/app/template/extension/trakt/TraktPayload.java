package app.template.extension.trakt;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure helpers for the Trakt history request, kept free of Android types so they can be unit tested. */
public final class TraktPayload {
    private static final Pattern TMDB_MOVIE = Pattern.compile("/movie/([0-9]{1,10})");
    private static final Pattern IMDB = Pattern.compile("(tt[0-9]{5,15})");

    private TraktPayload() {}

    /** TMDB movie id from a Letterboxd TMDB link such as {@code https://www.themoviedb.org/movie/603/}. */
    public static String tmdbId(String url) {
        if (url == null) return null;
        Matcher match = TMDB_MOVIE.matcher(url);
        return match.find() ? match.group(1) : null;
    }

    public static String imdbId(String url) {
        if (url == null) return null;
        Matcher match = IMDB.matcher(url);
        return match.find() ? match.group(1) : null;
    }

    /** UTC timestamp in the form Trakt expects for {@code watched_at}. */
    public static String watchedAt(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis).toString();
    }

    /**
     * One film as Trakt wants it: Letterboxd film identity plus, for a watch, the moment it was marked
     * watched ({@code watchedAt} is null for watchlist changes). Ids are preferred by Trakt; title and
     * year are only a fallback when neither id is known.
     */
    public static JSONObject movie(String tmdb, String imdb, String title, int year, String watchedAt)
            throws JSONException {
        JSONObject ids = new JSONObject();
        if (tmdb != null) ids.put("tmdb", Long.parseLong(tmdb));
        if (imdb != null) ids.put("imdb", imdb);
        JSONObject movie = new JSONObject();
        if (watchedAt != null) movie.put("watched_at", watchedAt);
        if (ids.length() > 0) {
            movie.put("ids", ids);
        } else if (title != null && !title.isEmpty()) {
            movie.put("title", title);
            if (year > 0) movie.put("year", year);
        } else {
            return null; // nothing Trakt could match
        }
        return movie;
    }

    /** {@code POST /sync/history} body. */
    public static JSONObject history(JSONArray movies) throws JSONException {
        return new JSONObject().put("movies", movies);
    }

    /** Number of movies Trakt could not match in a {@code /sync/history} response. */
    public static int notFound(String responseBody) {
        try {
            JSONObject root = new JSONObject(responseBody);
            JSONObject missing = root.optJSONObject("not_found");
            JSONArray movies = missing == null ? null : missing.optJSONArray("movies");
            return movies == null ? 0 : movies.length();
        } catch (Exception ignored) {
            return 0;
        }
    }
}
