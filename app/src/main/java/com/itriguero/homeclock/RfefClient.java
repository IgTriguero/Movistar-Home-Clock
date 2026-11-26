package com.itriguero.homeclock;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cliente de la RFEF para As Celtas (Celta Femenino).
 *
 * Usa la web oficial, sin registro ni API key. Consulta la competición
 * jornada a jornada y guarda en disco un calendario compacto para no repetir
 * peticiones. La RFEF da programación y resultado final, pero no minuto a
 * minuto.
 */
public final class RfefClient {

    private static final String RESULTS_URL =
            "https://rfef.es/es/resultados?competition=33836146&group=33836147";
    // La RFEF numera las temporadas desde 2004-2005 (2026-2027 = 22). Sin el
    // parámetro season la página devuelve su error de servicio y los selects
    // de jornada quedan vacíos.
    private static final int FIRST_SEASON_START_YEAR = 2004;
    private static final String AJAX_URL = "https://rfef.es/novanet-content";
    private static final String GROUP_ID = "33836147";
    private static final String COMPETITION = "2ª Federación Femenina";
    private static final String TRACKED_NAME = "As Celtas";
    private static final long TRACKED_ID = -21677726L;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) HomeClock/1.0";

    private static final String CACHE_FILE = "rfef_cache.json";
    private static final long JOURNEY_MAP_TTL_MS = 7L * 24 * 60 * 60 * 1000;
    private static final long IDLE_TTL_MS = 6L * 60 * 60 * 1000;
    private static final long LIVE_TTL_MS = 5L * 60 * 1000;
    private static final long MATCH_DURATION_MS = 3L * 60 * 60 * 1000;
    private static final long RESULT_SETTLE_MS = 2L * 60 * 60 * 1000;
    private static final long REFRESH_BEFORE_MS = 30L * 60 * 1000;
    private static final int JOURNEY_DATE_MARGIN_DAYS = 3;

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DMY_DASH = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    private static final DateTimeFormatter YMD = DateTimeFormatter.ISO_LOCAL_DATE;

    private static final Pattern JOURNEY_SELECT = Pattern.compile(
            "<select[^>]*id=\"edit-journey\"[^>]*>(.*?)</select>", Pattern.DOTALL);
    private static final Pattern JOURNEY_OPTION = Pattern.compile(
            "<option value=\"(\\d+)\"[^>]*>\\s*\\d+\\s*\\((\\d{2}-\\d{2}-\\d{4})\\)\\s*</option>");
    private static final Pattern ROW_SPLIT = Pattern.compile(
            "<div class=\"row mx-auto align-items-stretch");
    private static final Pattern HOME = Pattern.compile(
            "<div class=\"text-center fw-bold\">\\s*(.*?)\\s*</div>", Pattern.DOTALL);
    private static final Pattern AWAY = Pattern.compile(
            "<div class=\"fw-bold text-center text-md-right\">\\s*(.*?)\\s*</div>",
            Pattern.DOTALL);
    private static final Pattern DATE_TIME = Pattern.compile(
            "(\\d{2}/\\d{2}/\\d{4})(?:\\s*-\\s*(\\d{2}:\\d{2}))?");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern ENTITY = Pattern.compile("&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);");
    private static final Pattern SCORE = Pattern.compile(
            "<div class=\"text-lg\">\\s*(.*?)\\s*</div>", Pattern.DOTALL);
    private static final Pattern SCORE_NUMBERS = Pattern.compile("(\\d+)\\s*-\\s*(\\d+)");
    private static final Pattern ACTA = Pattern.compile("CodActa=(\\d+)");
    private static final Pattern JORNADA_HEADING = Pattern.compile(
            "<h3[^>]*>\\s*Jornada\\s+(\\d+)\\s*</h3>", Pattern.DOTALL);

    private static final Object LOCK = new Object();

    private RfefClient() {
    }

    /**
     * Resultado de una consulta a la RFEF. {@code fromCache} solo es true
     * cuando alguna parte de los datos se sirvió de la caché local porque la
     * petición de red falló. El uso normal de la caché por TTL no se marca:
     * no es un fallback, es el comportamiento esperado.
     */
    public static final class FetchResult {
        public final List<Match> matches;
        public final boolean fromCache;

        FetchResult(List<Match> matches, boolean fromCache) {
            this.matches = matches == null ? new ArrayList<>() : matches;
            this.fromCache = fromCache;
        }
    }

    /** Capa HTTP inyectable para poder probar el fallback sin red. */
    interface Transport {
        String get(String url) throws Exception;

        String post(String url, String body) throws Exception;
    }

    /** Sin calendario, pero con la página inicial si se llegó a descargar. */
    static final class CalendarUnavailableException extends RuntimeException {
        final String page;

        CalendarUnavailableException(String page) {
            super("RFEF: no se pudo obtener el calendario");
            this.page = page;
        }
    }

    private static final Transport HTTP = new Transport() {
        @Override
        public String get(String url) throws Exception {
            return httpGet(url);
        }

        @Override
        public String post(String url, String body) throws Exception {
            return httpPost(url, body);
        }
    };

    public static FetchResult fetch(Context context, LocalDate date) throws Exception {
        return fetch(context.getFilesDir(), date, HTTP);
    }

    static FetchResult fetch(File dir, LocalDate date, Transport transport) throws Exception {
        synchronized (LOCK) {
            JSONObject cache = loadCache(dir);
            CalendarUnavailableException calendarError = null;
            boolean fromCache = false;
            try {
                fromCache = ensureJourneys(dir, cache, transport);
            } catch (CalendarUnavailableException e) {
                // Sin calendario no se puede recorrer la temporada, pero la
                // página inicial aún puede traer la jornada actual.
                calendarError = e;
            }

            JSONArray journeys = cache.optJSONArray("journeys");
            JSONObject data = cache.optJSONObject("data");
            if (data == null) {
                data = new JSONObject();
                cache.put("data", data);
            }
            if (journeys == null) journeys = new JSONArray();

            long now = System.currentTimeMillis();
            List<Match> result = new ArrayList<>();
            boolean fetchFailed = false;

            for (int i = 0; i < journeys.length(); i++) {
                JSONArray pair = journeys.optJSONArray(i);
                if (pair == null || pair.length() < 2) continue;

                int journey = pair.optInt(0);
                LocalDate weekend;
                try {
                    weekend = LocalDate.parse(pair.optString(1), YMD);
                } catch (Exception e) {
                    continue;
                }
                long distance = Math.abs(ChronoUnit.DAYS.between(weekend, date));
                if (distance > JOURNEY_DATE_MARGIN_DAYS) continue;

                String key = String.valueOf(journey);
                JSONObject entry = data.optJSONObject(key);
                if (entry == null || needsRefresh(entry, date, now)) {
                    JSONObject fresh = fetchJourney(journey, transport);
                    if (fresh != null) {
                        fresh.put("fetched", now);
                        data.put(key, fresh);
                        saveCache(dir, cache);
                        entry = fresh;
                    } else if (entry != null) {
                        // La jornada no se pudo refrescar: se usa la copia local.
                        fromCache = true;
                    } else {
                        fetchFailed = true;
                    }
                }
                if (entry != null) {
                    addMatches(result, entry.optJSONArray("items"), journey, date, now);
                }
            }

            // La página inicial de resultados sigue trayendo la jornada
            // actual aunque el calendario o el endpoint AJAX fallen. Si no
            // hay datos de la jornada pedida, se intenta leer esa página
            // antes de darla por vacía; así una instalación limpia no se
            // queda sin el partido.
            if (result.isEmpty()) {
                if (calendarError != null && calendarError.page == null) {
                    // La petición del calendario ni siquiera trajo página:
                    // no se repite el timeout con la misma fuente caída.
                    throw calendarError;
                }
                try {
                    String page = calendarError != null
                            ? calendarError.page
                            : transport.get(resultsUrl(LocalDate.now(MADRID)));
                    int pageJourney = parseJourneyNumber(page);
                    JSONArray pageItems = parseMatches(page);
                    addMatches(result, pageItems, pageJourney, date, now);
                    if (pageJourney > 0 && pageItems.length() > 0) {
                        JSONObject entry = new JSONObject();
                        entry.put("items", pageItems);
                        entry.put("fetched", now);
                        data.put(String.valueOf(pageJourney), entry);
                        saveCache(dir, cache);
                    }
                } catch (Exception e) {
                    if (calendarError != null) {
                        calendarError.addSuppressed(e);
                    } else if (fetchFailed) {
                        throw new RuntimeException("RFEF: respuesta inesperada", e);
                    }
                }
                if (result.isEmpty()) {
                    if (calendarError != null) throw calendarError;
                    if (fetchFailed) throw new RuntimeException("RFEF: respuesta inesperada");
                }
            }

            return new FetchResult(result, fromCache);
        }
    }

    /**
     * La RFEF cuenta las temporadas desde 2004-2005 y la nueva arranca en
     * julio: 2026-2027 es la 22.
     */
    static int seasonId(LocalDate today) {
        int startYear = today.getMonthValue() >= 7 ? today.getYear() : today.getYear() - 1;
        return startYear - FIRST_SEASON_START_YEAR;
    }

    static String resultsUrl(LocalDate today) {
        return RESULTS_URL + "&season=" + seasonId(today);
    }

    static int parseJourneyNumber(String html) {
        if (html == null) return 0;
        Matcher matcher = JORNADA_HEADING.matcher(html);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    /**
     * @return true si el calendario se sirvió de la caché porque la red falló.
     */
    private static boolean ensureJourneys(File dir, JSONObject cache, Transport transport)
            throws Exception {
        long updated = cache.optLong("journeysUpdated", 0);
        JSONArray existing = cache.optJSONArray("journeys");
        boolean valid = existing != null && existing.length() > 0;

        if (valid && System.currentTimeMillis() - updated < JOURNEY_MAP_TTL_MS) {
            return false;
        }

        String page = null;
        JSONArray parsed = null;
        try {
            page = transport.get(resultsUrl(LocalDate.now(MADRID)));
            parsed = parseJourneys(page);
        } catch (Exception ignored) {
            // Si la RFEF no responde, se usa el calendario que ya tuviéramos.
        }

        if (parsed != null && parsed.length() > 0) {
            cache.put("journeys", parsed);
            cache.put("journeysUpdated", System.currentTimeMillis());
            saveCache(dir, cache);
            return false;
        }
        if (!valid) {
            throw new CalendarUnavailableException(page);
        }
        return true;
    }

    private static boolean needsRefresh(JSONObject entry, LocalDate date, long now) {
        long fetched = entry.optLong("fetched", 0);
        if (fetched <= 0) return true;

        long age = now - fetched;
        JSONArray items = entry.optJSONArray("items");
        long kickoff = 0;
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || !date.toString().equals(item.optString("date"))) continue;
                long start = item.optLong("start", 0);
                if (start > 0 && (kickoff == 0 || start < kickoff)) kickoff = start;
            }
        }

        if (kickoff > 0
                && now >= kickoff - REFRESH_BEFORE_MS
                && now <= kickoff + MATCH_DURATION_MS) {
            return age > LIVE_TTL_MS;
        }
        return age > IDLE_TTL_MS;
    }

    private static JSONObject fetchJourney(int journey, Transport transport) {
        try {
            String parameters = "{\"group\":\"" + GROUP_ID + "\",\"journey\":\""
                    + journey + "\",\"type\":\"results\"}";
            String body = "parameters=" + URLEncoder.encode(parameters, "UTF-8");
            String html = transport.post(AJAX_URL, body);
            if (html.contains("Error al obtener los datos")) return null;
            // El endpoint antiguo puede devolver una página completa sin la
            // jornada. En ese caso no es un resultado vacío válido.
            if (!html.contains("row mx-auto align-items-stretch")) return null;

            JSONArray items = parseMatches(html);
            if (items.length() == 0 && html.contains("As Celtas")) return null;

            JSONObject entry = new JSONObject();
            entry.put("items", items);
            return entry;
        } catch (Exception e) {
            return null;
        }
    }

    static JSONArray parseJourneys(String html) throws Exception {
        Matcher select = JOURNEY_SELECT.matcher(html);
        if (!select.find()) return null;

        JSONArray result = new JSONArray();
        Matcher option = JOURNEY_OPTION.matcher(select.group(1));
        while (option.find()) {
            LocalDate weekend = LocalDate.parse(option.group(2), DMY_DASH);
            JSONArray pair = new JSONArray();
            pair.put(Integer.parseInt(option.group(1)));
            pair.put(weekend.format(YMD));
            result.put(pair);
        }
        return result;
    }

    static JSONArray parseMatches(String html) throws Exception {
        JSONArray items = new JSONArray();
        String[] chunks = ROW_SPLIT.split(html);

        for (int i = 1; i < chunks.length; i++) {
            String chunk = chunks[i];
            String lowerChunk = chunk.toLowerCase(Locale.ROOT);
            String specialStatus = "";
            if (lowerChunk.contains("aplazado") || lowerChunk.contains("suspend")) {
                specialStatus = "POSTPONED";
            } else if (lowerChunk.contains("cancelado")) {
                specialStatus = "CANCELLED";
            }

            Matcher homeMatcher = HOME.matcher(chunk);
            Matcher awayMatcher = AWAY.matcher(chunk);
            Matcher dateMatcher = DATE_TIME.matcher(chunk);
            if (!homeMatcher.find() || !awayMatcher.find() || !dateMatcher.find()) continue;

            String home = cleanText(homeMatcher.group(1));
            String away = cleanText(awayMatcher.group(1));
            if (!isAsCeltas(home) && !isAsCeltas(away)) continue;

            String time = dateMatcher.group(2);
            LocalDate matchDate;
            LocalTime matchTime;
            try {
                matchDate = LocalDate.parse(dateMatcher.group(1), DMY);
                matchTime = time == null ? LocalTime.MIDNIGHT : LocalTime.parse(time);
            } catch (Exception e) {
                continue;
            }

            int homeScore = -1;
            int awayScore = -1;
            Matcher scoreMatcher = SCORE.matcher(chunk);
            if (scoreMatcher.find()) {
                Matcher numbers = SCORE_NUMBERS.matcher(scoreMatcher.group(1));
                if (numbers.find()) {
                    homeScore = Integer.parseInt(numbers.group(1));
                    awayScore = Integer.parseInt(numbers.group(2));
                }
            }

            JSONObject item = new JSONObject();
            item.put("date", matchDate.format(YMD));
            item.put("time", time == null ? "" : time);
            item.put("start", matchDate.atTime(matchTime).atZone(MADRID)
                    .toInstant().toEpochMilli());
            item.put("home", home);
            item.put("away", away);
            item.put("hs", homeScore);
            item.put("as", awayScore);
            if (!specialStatus.isEmpty()) item.put("status", specialStatus);

            Matcher actaMatcher = ACTA.matcher(chunk);
            if (actaMatcher.find()) item.put("acta", actaMatcher.group(1));

            items.put(item);
        }
        return items;
    }

    private static void addMatches(List<Match> out, JSONArray items, int journey,
                                   LocalDate date, long now) {
        if (items == null) return;

        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !date.toString().equals(item.optString("date"))) continue;

            long start = item.optLong("start", 0);
            if (start <= 0) continue;

            String home = item.optString("home", "");
            String away = item.optString("away", "");
            boolean homeTracked = isAsCeltas(home);
            int homeScore = item.optInt("hs", -1);
            int awayScore = item.optInt("as", -1);

            Match match = new Match();
            String acta = item.optString("acta", "");
            if (!acta.isEmpty()) {
                try {
                    match.id = -Long.parseLong(acta);
                } catch (NumberFormatException e) {
                    match.id = -(journey * 1000L + i + 1);
                }
            } else {
                match.id = -(journey * 1000L + i + 1);
            }

            match.sourceId = RfefSource.ID;
            match.sport = "Fútbol";
            match.competition = COMPETITION;
            match.startMillis = start;
            match.timeTbd = item.optString("time", "").isEmpty();
            match.statusText = "";
            match.gameTimeDisplay = "";
            match.gameTime = -1;
            match.homeId = homeTracked ? TRACKED_ID : -(100000L + i);
            match.awayId = homeTracked ? -(100000L + i) : TRACKED_ID;
            match.homeName = home;
            match.awayName = away;
            match.homeScore = homeScore;
            match.awayScore = awayScore;
            match.scoreKnown = homeScore >= 0 && awayScore >= 0;
            match.trackedIsHome = homeTracked;
            match.trackedName = TRACKED_NAME;
            match.opponentName = homeTracked ? away : home;
            match.trackedId = TrackedTeam.AS_CELTAS_ID;
            match.homeTracked = homeTracked;
            match.awayTracked = !homeTracked;

            String specialStatus = item.optString("status", "");
            if ("POSTPONED".equals(specialStatus) || "CANCELLED".equals(specialStatus)) {
                match.status = "POSTPONED".equals(specialStatus)
                        ? MatchStatus.POSTPONED : MatchStatus.CANCELLED;
                match.scoreKnown = false;
                match.homeScore = -1;
                match.awayScore = -1;
                out.add(match);
                continue;
            }

            boolean pastDay = date.isBefore(LocalDate.now(MADRID));
            match.status = MatchTimeStatus.resolve(
                    pastDay, match.timeTbd, match.scoreKnown,
                    start, now, RESULT_SETTLE_MS, MATCH_DURATION_MS);

            out.add(match);
        }
    }

    private static boolean isAsCeltas(String name) {
        return name != null
                && name.toLowerCase(Locale.ROOT).contains("celta");
    }

    /**
     * Limpia el HTML de un nombre de equipo sin depender de android.text.Html,
     * para que el parser pueda validarse en la JVM y en el contrato diario.
     * Equivale a quitar etiquetas, decodificar entidades y colapsar espacios.
     */
    static String cleanText(String raw) {
        if (raw == null || raw.isEmpty()) return "";

        String text = TAG.matcher(raw).replaceAll(" ");
        Matcher entity = ENTITY.matcher(text);
        StringBuffer out = new StringBuffer();
        while (entity.find()) {
            String replacement = decodeEntity(entity.group(1));
            entity.appendReplacement(out, Matcher.quoteReplacement(
                    replacement == null ? entity.group() : replacement));
        }
        entity.appendTail(out);
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    /** Devuelve null si la entidad no se reconoce, para dejarla intacta. */
    private static String decodeEntity(String token) {
        if (token.startsWith("#")) {
            try {
                int codePoint = token.startsWith("#x") || token.startsWith("#X")
                        ? Integer.parseInt(token.substring(2), 16)
                        : Integer.parseInt(token.substring(1));
                if (!Character.isValidCodePoint(codePoint)) return null;
                return new String(Character.toChars(codePoint));
            } catch (RuntimeException e) {
                return null;
            }
        }
        switch (token) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp": return " ";
            case "aacute": return "á";
            case "eacute": return "é";
            case "iacute": return "í";
            case "oacute": return "ó";
            case "uacute": return "ú";
            case "Aacute": return "Á";
            case "Eacute": return "É";
            case "Iacute": return "Í";
            case "Oacute": return "Ó";
            case "Uacute": return "Ú";
            case "ntilde": return "ñ";
            case "Ntilde": return "Ñ";
            case "uuml": return "ü";
            case "Uuml": return "Ü";
            default: return null;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new RuntimeException("HTTP " + code);
            return read(conn);
        } finally {
            conn.disconnect();
        }
    }

    private static String httpPost(String url, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        conn.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded; charset=UTF-8");
        conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code != 200) throw new RuntimeException("HTTP " + code);
            return read(conn);
        } finally {
            conn.disconnect();
        }
    }

    private static String read(HttpURLConnection conn) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static JSONObject loadCache(File dir) {
        File file = new File(dir, CACHE_FILE);
        if (!file.exists()) return new JSONObject();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[(int) file.length()];
            int read = in.read(buffer);
            if (read <= 0) return new JSONObject();
            return new JSONObject(new String(buffer, 0, read, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void saveCache(File dir, JSONObject cache) {
        String json = cache.toString();
        File file = new File(dir, CACHE_FILE);
        File tmp = new File(dir, CACHE_FILE + ".tmp");

        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return;
        }

        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                // Sin caché se vuelve a consultar la próxima vez.
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }
}
