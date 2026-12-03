package com.itriguero.homeclock;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RfefClientFallbackTest {

    private static final LocalDate MATCH_DAY = LocalDate.of(2026, 11, 22);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void usesCurrentPageWhenCalendarIsUnavailable() throws Exception {
        int[] calls = new int[2];
        RfefClient.Transport transport = new RfefClient.Transport() {
            @Override
            public String get(String url) throws Exception {
                calls[0]++;
                return fixture();
            }

            @Override
            public String post(String url, String body) {
                calls[1]++;
                return "Error al obtener los datos del servicio web";
            }
        };

        RfefClient.FetchResult result = RfefClient.fetch(tmp.getRoot(), MATCH_DAY, transport);

        assertFalse(result.fromCache);
        assertEquals(1, result.matches.size());
        Match match = result.matches.get(0);
        assertEquals("Real Racing Club de Santander", match.homeName);
        assertEquals("As Celtas", match.awayName);
        assertFalse(match.trackedIsHome);
        assertTrue(match.scoreKnown);
        assertEquals(1.0, match.homeScore, 0.0);
        assertEquals(0.0, match.awayScore, 0.0);
        assertEquals(MatchStatus.FINISHED, match.status);
        assertEquals("La página del calendario se reutiliza", 1, calls[0]);
        assertEquals("Sin calendario no se llama al endpoint por jornada", 0, calls[1]);
    }

    @Test
    public void failsFastWhenCalendarRequestFails() throws Exception {
        int[] calls = new int[1];
        RfefClient.Transport transport = new RfefClient.Transport() {
            @Override
            public String get(String url) throws Exception {
                calls[0]++;
                throw new IOException("sin red");
            }

            @Override
            public String post(String url, String body) {
                throw new AssertionError("No debe consultar la jornada sin calendario");
            }
        };

        try {
            RfefClient.fetch(tmp.getRoot(), MATCH_DAY, transport);
            fail("Sin red debe fallar sin repetir la petición");
        } catch (RuntimeException e) {
            assertEquals("RFEF: no se pudo obtener el calendario", e.getMessage());
        }
        assertEquals("No se repite el timeout de la fuente caída", 1, calls[0]);
    }

    @Test
    public void failsWithoutCalendarWhenPageHasNoMatchForDate() throws Exception {
        RfefClient.Transport transport = new RfefClient.Transport() {
            @Override
            public String get(String url) throws Exception {
                return fixture();
            }

            @Override
            public String post(String url, String body) {
                return "Error al obtener los datos del servicio web";
            }
        };

        try {
            RfefClient.fetch(tmp.getRoot(), MATCH_DAY.plusWeeks(1), transport);
            fail("Sin calendario y sin partido en la página debe fallar");
        } catch (RuntimeException e) {
            assertEquals("RFEF: no se pudo obtener el calendario", e.getMessage());
        }
    }

    @Test
    public void usesJourneyEndpointWhenCalendarIsAvailable() throws Exception {
        String page = "<select id=\"edit-journey\">"
                + "<option value=\"10\">10 (22-11-2026)</option></select>";
        int[] calls = new int[2];
        RfefClient.Transport transport = new RfefClient.Transport() {
            @Override
            public String get(String url) {
                calls[0]++;
                return page;
            }

            @Override
            public String post(String url, String body) throws Exception {
                calls[1]++;
                return fixture();
            }
        };

        RfefClient.FetchResult result = RfefClient.fetch(tmp.getRoot(), MATCH_DAY, transport);

        assertFalse(result.fromCache);
        assertEquals(1, result.matches.size());
        assertEquals("As Celtas", result.matches.get(0).awayName);
        assertEquals("Un GET para el calendario", 1, calls[0]);
        assertEquals("Un POST para la jornada", 1, calls[1]);
    }

    @Test
    public void servesPageMatchWhenHeadingMissingAndJourneyEndpointFails() throws Exception {
        String page = fixture()
                .replaceAll("(?s)<h3.*?</h3>", "")
                .replace("<option value=\"_none\" selected=\"selected\">– Seleccionar –</option>",
                        "<option value=\"_none\" selected=\"selected\">– Seleccionar –</option>"
                                + "<option value=\"10\">10 (22-11-2026)</option>");
        RfefClient.Transport transport = new RfefClient.Transport() {
            @Override
            public String get(String url) {
                return page;
            }

            @Override
            public String post(String url, String body) {
                return "Error al obtener los datos del servicio web";
            }
        };

        RfefClient.FetchResult result = RfefClient.fetch(tmp.getRoot(), MATCH_DAY, transport);

        assertFalse(result.fromCache);
        assertEquals(1, result.matches.size());
        assertEquals("As Celtas", result.matches.get(0).awayName);
    }

    private static String fixture() throws Exception {
        try (InputStream input = RfefClientFallbackTest.class
                .getResourceAsStream("/fixtures/rfef_page_fallback.html")) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
