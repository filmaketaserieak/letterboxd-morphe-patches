package app.template.extension.trakt;

import org.json.JSONArray;
import org.json.JSONObject;

public final class TraktPayloadTest {
    public static void main(String[] args) throws Exception {
        require("603".equals(TraktPayload.tmdbId("https://www.themoviedb.org/movie/603/")), "tmdb id from slash url");
        require("603".equals(TraktPayload.tmdbId("https://www.themoviedb.org/movie/603-the-matrix")), "tmdb id from slug url");
        require(TraktPayload.tmdbId("https://www.themoviedb.org/tv/603/") == null, "tv link is not a movie");
        require(TraktPayload.tmdbId(null) == null, "null url");
        require("tt0133093".equals(TraktPayload.imdbId("https://www.imdb.com/title/tt0133093/maindetails")), "imdb id");
        require(TraktPayload.imdbId("https://example.com/") == null, "no imdb id");

        require("2026-12-16T08:13:00Z".equals(TraktPayload.watchedAt(1_797_408_780_000L)), "utc timestamp");

        JSONObject withIds = TraktPayload.movie("603", "tt0133093", "The Matrix", 1999, "2026-12-16T08:13:00Z");
        require(withIds.getJSONObject("ids").getLong("tmdb") == 603L, "tmdb id sent as a number");
        require("tt0133093".equals(withIds.getJSONObject("ids").getString("imdb")), "imdb id sent");
        require(!withIds.has("title"), "ids make title unnecessary");
        require("2026-12-16T08:13:00Z".equals(withIds.getString("watched_at")), "watched_at carried");

        JSONObject watchlistItem = TraktPayload.movie("603", null, "The Matrix", 1999, null);
        require(!watchlistItem.has("watched_at"), "no watched_at on a watchlist item");
        require(watchlistItem.getJSONObject("ids").getLong("tmdb") == 603L, "watchlist item keeps its ids");

        JSONObject onlyImdb = TraktPayload.movie(null, "tt0133093", null, 0, "2026-12-16T08:13:00Z");
        require(!onlyImdb.getJSONObject("ids").has("tmdb"), "missing tmdb omitted");

        JSONObject byTitle = TraktPayload.movie(null, null, "Primer", 2004, "2026-12-16T08:13:00Z");
        require("Primer".equals(byTitle.getString("title")) && byTitle.getInt("year") == 2004, "title and year fallback");
        require(!byTitle.has("ids"), "no empty ids object");

        require(TraktPayload.movie(null, null, null, 0, "2026-12-16T08:13:00Z") == null, "nothing to match");
        require(TraktPayload.movie(null, null, "", 2004, "2026-12-16T08:13:00Z") == null, "empty title is nothing");

        JSONArray list = new JSONArray().put(withIds).put(byTitle);
        require(TraktPayload.history(list).getJSONArray("movies").length() == 2, "history wraps movies");

        require(TraktPayload.notFound("{\"added\":{\"movies\":1},\"not_found\":{\"movies\":[{\"ids\":{}}]}}") == 1, "not found counted");
        require(TraktPayload.notFound("{\"added\":{\"movies\":1},\"not_found\":{\"movies\":[]}}") == 0, "none missing");
        require(TraktPayload.notFound("not json") == 0, "bad body tolerated");
        System.out.println("TraktPayloadTest passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
