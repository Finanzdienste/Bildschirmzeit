package de.finanzdienste.bildschirmzeit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Diskret (Diskret.kt): Erotikseiten und von Tobi zusammengelegte Seiten
 * erscheinen nie mit Namen – sie zählen zu „Sonstiges“. Erfundene
 * Beispiele (außer den großen, allgemein bekannten Namen der Erkennung).
 */
class DiskretTest {
    private val ff = "org.mozilla.firefox"

    @Test
    fun erotikAmNamenErkannt() {
        for (ja in listOf("pornhub.com", "beispiel-porno.de", "xvideos.com", "beispiel.xxx", "beispiel.porn", "sexshop-beispiel.de",
            "sex-beispiel.de", "camgirl-beispiel.com", "beeg.com", "onlyfans.com", "beispiel-hentai.net")) {
            assertTrue(ja, Erotik.ist(ja))
        }
        // Keine Fehltreffer: „sex“ mitten im Wort, Nudeln, das Übliche.
        for (nein in listOf("youtube.com", "spiegel.de", "wikipedia.org", "sussex.ac.uk", "essex.gov.uk", "middlesex.ac.uk",
            "nudelrezepte.de", "finanzdienste.github.io", OHNE_DOMAIN, DISKRET_DOMAIN)) {
            assertFalse(nein, Erotik.ist(nein))
        }
    }

    @Test
    fun derDienstMerktSichKeinenNamen() {
        val verborgen = { d: String -> Erotik.ist(d) || d == "meine-seite.de" }
        // Als diskrete Seite (zählt als unproduktiv), seit v37 mit dem Namen dahinter – für „Firefox“ antippen in der App.
        // Suche und private Tabs weiter OHNE_DOMAIN.
        assertEquals(true to "?diskret:beispiel-porno.de", zuMerken(ff, Befund.Seite("beispiel-porno.de"), verborgen))
        assertEquals(true to diskret("meine-seite.de"), zuMerken(CHROME, Befund.Seite("meine-seite.de"), verborgen))
        assertTrue(istDiskret(diskret("meine-seite.de")) && istDiskret(DISKRET_DOMAIN) && !istDiskret(OHNE_DOMAIN))
        assertEquals("meine-seite.de", diskretName(diskret("meine-seite.de")))
        assertNull(diskretName(DISKRET_DOMAIN))
        assertNull(diskretName("meine-seite.de"))
        assertTrue(namenlos(diskret("meine-seite.de")))
        assertFalse(Erotik.ist(diskret("beispiel-porno.de")))
        assertEquals(true to OHNE_DOMAIN, zuMerken(ff, Befund.Keine, verborgen))
        assertEquals(true to OHNE_DOMAIN, zuMerken(ff, Befund.Privat, verborgen))
        assertTrue(namenlos(DISKRET_DOMAIN) && namenlos(OHNE_DOMAIN) && !namenlos("youtube.com"))
        assertEquals(true to "youtube.com", zuMerken(ff, Befund.Seite("youtube.com"), verborgen))
        // Ohne Angabe wie bisher.
        assertEquals(true to "beispiel-porno.de", zuMerken(ff, Befund.Seite("beispiel-porno.de")))
    }

    /** Seit v28 zählen sie zu „Firefox“ (Tobi, 25.11.: „statt sonstiges können wir das ja einfach Firefox nennen“). */
    @Test
    fun angezeigtNurAlsFirefox() {
        val posten = listOf(
            Posten(seitenSchluessel(ff, "beispiel-porno.de"), "beispiel-porno.de", 3600L),
            Posten(seitenSchluessel(CHROME, "meine-seite.de"), "meine-seite.de", 900L),
            Posten(seitenSchluessel(ff, "youtube.com"), "youtube.com", 600L),
        )
        val gezeigt = webseitenZusammenfassen(posten, verborgen = { Erotik.ist(it) || it == "meine-seite.de" })
        assertEquals(listOf("Firefox" to 4500L, "youtube.com" to 600L), gezeigt.map { it.name to it.sekunden })
        assertEquals(ff, gezeigt.first().schluessel)
        // Auch in der Statistik, und eine verborgene lässt sich nicht als einzelne Seite wählen.
        val tag = LocalDate.of(2026, 11, 16)
        val verlauf = mapOf(tag to Tag(tag, sortiert(posten), fertig = true))
        val a = auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, verborgen = { Erotik.ist(it) || it == "meine-seite.de" })
        assertEquals(listOf("Firefox", "youtube.com"), a.apps.map { it.name })
        val nur = auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, nur = WEBSEITE + "meine-seite.de", verborgen = { it == "meine-seite.de" })
        assertEquals(0L, nur.gesamt)
    }

    @Test
    fun imVerlaufDiskretDieZeitBleibt() {
        val tag = Tag(
            LocalDate.of(2026, 11, 16),
            sortiert(
                listOf(
                    Posten(seitenSchluessel(ff, "beispiel-porno.de"), "beispiel-porno.de", 600L),
                    Posten(seitenSchluessel(ff, OHNE_DOMAIN), SONSTIGE_NAME, 60L),
                    Posten(seitenSchluessel(ff, "youtube.com"), "youtube.com", 300L),
                    Posten(ff, "Firefox", 100L),
                ),
            ),
            fertig = true,
        )
        val neu = diskretMachen(tag, Erotik::ist)!!
        // Die Erotikseite wird eine diskrete Seite (zählt als unproduktiv, ihr Name nur noch hinter dem Zeichen), die Suche bleibt, wie sie war.
        val k = seitenSchluessel(ff, diskret("beispiel-porno.de"))
        assertEquals(
            mapOf(k to 600L, seitenSchluessel(ff, OHNE_DOMAIN) to 60L, seitenSchluessel(ff, "youtube.com") to 300L, ff to 100L),
            neu.posten.associate { it.schluessel to it.sekunden },
        )
        assertEquals(FIREFOX_NAME, neu.posten.single { it.schluessel == k }.name)
        assertEquals(tag.gesamt, neu.gesamt)
        assertEquals(tag.androidTeil(), neu.androidTeil())
        // Als Name steht nirgends die Seite – sie steckt nur im Schlüssel, für „Firefox“ antippen.
        assertTrue(neu.posten.none { "porno" in it.name })
        assertEquals(FIREFOX_NAME, anzeigename(k))
        // Nichts zu tun: null.
        assertNull(diskretMachen(neu, Erotik::ist))
    }

    /**
     * Tobi, 8.12.: „Pornos sammeln wir ja unter Firefox oder? Ich würde
     * innerhalb der App doch gern auf Firefox klicken können und dort die
     * Verteilung der pornseiten sehen“. In der Liste und im Widget nur
     * „Firefox“; die Teile (Auswertung.teile) nennen jede Seite mit Namen.
     * Gegen v36 rot.
     */
    @Test
    fun firefoxZeigtWasDarinSteckt() {
        val tag = LocalDate.of(2026, 12, 8)
        val posten = listOf(
            Posten(seitenSchluessel(ff, diskret("beispiel-porno.de")), FIREFOX_NAME, 1800L),
            Posten(seitenSchluessel(CHROME, diskret("beispiel-porno.de")), FIREFOX_NAME, 120L),
            Posten(seitenSchluessel(ff, diskret("anderes-beispiel.xxx")), FIREFOX_NAME, 600L),
            // v35/v36: diskret ohne Namen.
            Posten(seitenSchluessel(ff, DISKRET_DOMAIN), FIREFOX_NAME, 240L),
            Posten(seitenSchluessel(ff, OHNE_DOMAIN), FIREFOX_NAME, 300L),
            Posten(seitenSchluessel(ff, "klein.de"), "klein.de", 60L),
            Posten(ff, "Firefox", 180L),
            Posten("com.beispiel.chat", "Chat", 900L),
        )
        val verlauf = mapOf(tag to Tag(tag, sortiert(posten), fertig = true))
        // Im Widget und in der Liste: nur „Firefox“ (alles zusammen) und Chat.
        assertEquals(listOf(FIREFOX_NAME to 3300L, "Chat" to 900L), webseitenZusammenfassen(posten).map { it.name to it.sekunden })
        val alle = auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag)
        assertEquals(listOf(FIREFOX_NAME, "Chat"), alle.apps.map { it.name })
        assertTrue(alle.teile.isEmpty())
        // „Firefox“ antippen: was darin steckt, beide Browser zusammen – erst das Diskrete, dann der Rest
        // (Tobi, 8.12., zur ersten Fassung: „Manche davon sind garkeine porno seiten“).
        val firefox = auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, nur = ff)
        assertEquals(
            listOf("beispiel-porno.de" to 1920L, "anderes-beispiel.xxx" to 600L, "Bis 8.12., ohne Namen" to 240L),
            firefox.diskreteTeile.map { it.name to it.sekunden },
        )
        assertEquals(
            listOf("Ohne Namen (Suche, neuer Tab, privat)" to 300L, "Firefox selbst" to 180L, "klein.de" to 60L),
            firefox.uebrigeTeile.map { it.name to it.sekunden },
        )
        assertEquals(firefox.diskreteTeile + firefox.uebrigeTeile, firefox.teile)
        assertEquals(firefox.gesamt, firefox.teile.sumOf { it.sekunden })
        // Als diskret führen lässt sich nur eine übrige Seite mit Namen.
        assertEquals(listOf(null, null, "klein.de"), firefox.uebrigeTeile.map { markierbar(it) })
        // Als Seiten-Kachel (Buchstabe), nie aus dem Netz; Firefox selbst mit seinem Symbol.
        assertTrue(firefox.teile.filter { it.name != "Firefox selbst" }.all { istWebseite(it.schluessel) })
        assertEquals(ff, firefox.teile.single { it.name == "Firefox selbst" }.schluessel)
        // Tobi, 28.12.: „Was heißt diskret, name nicht gespeichert nochmal.“ – kurz, mit „?“, ein Tipp erklärt sie.
        assertEquals(listOf(false, false, true), firefox.diskreteTeile.map { ohneNamenDiskret(it) })
        assertTrue(firefox.uebrigeTeile.none { ohneNamenDiskret(it) })
        // Nur das Unproduktive: die diskreten Seiten.
        val un = auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, nur = ff, unproduktiv = { UnproduktivRegeln.vorgabe(it) }, filter = WidgetFilter.UNPRODUKTIV)
        assertEquals(listOf("beispiel-porno.de", "anderes-beispiel.xxx", "Bis 8.12., ohne Namen"), un.diskreteTeile.map { it.name })
        assertTrue(un.uebrigeTeile.isEmpty())
        // Eine gewöhnliche App hat keine Teile außer sich selbst.
        assertEquals(listOf("Chat"), auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, nur = "com.beispiel.chat").teile.map { it.name })
        // „Sonstiges“ antippen: die Dating-Apps, alle diskret.
        val mitApp = mapOf(tag to Tag(tag, sortiert(posten + Posten("com.tinder", "Tinder", 420L)), fertig = true))
        val sonstiges = auswerten(Zeitraum.um(Reiter.TAG, tag), mitApp, tag, tag, nur = SONSTIGES, appVerborgen = Partnersuche::app)
        assertEquals(listOf("Tinder"), sonstiges.diskreteTeile.map { it.name })
        assertTrue(sonstiges.uebrigeTeile.isEmpty())
    }

    /** Was die Erkennung 8.12. dazugelernt hat – Wörter wie „femdom“ (Seiten aus Tobis Liste nur als Prüfsumme, nie mit Namen im Repo). */
    @Test
    fun neueWoerter() {
        assertTrue(Erotik.ist("beispiel-femdom.de"))
        assertFalse(Erotik.ist("datenbank-beispiel.de"))
    }
    /** Tobi, 17.11.: Dating-Apps (und -Seiten) auch nie mit Namen – die Apps unter „Sonstiges“, die Seiten zu „Firefox“. */
    @Test
    fun datingAppsUndSeiten() {
        assertTrue(Partnersuche.app("com.tinder", "Tinder"))
        assertTrue(Partnersuche.app("de.beispiel.app", "Lovoo"))
        assertTrue(Partnersuche.app("com.beispiel.datingapp", "Beispiel"))
        assertTrue(Partnersuche.app("de.beispiel.app", "Beispiel Partnersuche"))
        assertFalse(Partnersuche.app("com.whatsapp", "WhatsApp"))
        assertFalse(Partnersuche.app("de.beispiel.hermes", "Hermes"))
        assertTrue(Partnersuche.seite("tinder.com"))
        assertTrue(Partnersuche.seite("parship.de"))
        assertTrue(Partnersuche.seite("beispiel-dating.de"))
        assertFalse(Partnersuche.seite("spiegel.de"))
        assertTrue(nieMitNamen("parship.de"))
        assertTrue(nieMitNamen("beeg.com"))
    }

    @Test
    fun appsUnterSonstiges() {
        val posten = listOf(
            Posten("com.tinder", "Tinder", 1200L),
            Posten("com.beispiel.chat", "Chat", 600L),
            Posten(seitenSchluessel(ff, "youtube.com"), "youtube.com", 400L),
        )
        val gezeigt = webseitenZusammenfassen(posten, { false }, Partnersuche::app)
        assertEquals(listOf("Sonstiges" to 1200L, "Chat" to 600L, "youtube.com" to 400L), gezeigt.map { it.name to it.sekunden })
        // Auch ohne eine einzige Seite.
        assertEquals(listOf("Sonstiges" to 1200L, "Chat" to 600L), webseitenZusammenfassen(posten.take(2), { false }, Partnersuche::app).map { it.name to it.sekunden })
        // In der Statistik, und „Sonstiges“ angetippt zählt die App mit.
        val tag = LocalDate.of(2026, 11, 16)
        val verlauf = mapOf(tag to Tag(tag, sortiert(posten), fertig = true))
        val a = auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, appVerborgen = Partnersuche::app)
        assertEquals(listOf("Sonstiges", "Chat", "youtube.com"), a.apps.map { it.name })
        // youtube.com (400 s) steht einzeln; in „Sonstiges“ nur die Dating-App.
        assertEquals(1200L, auswerten(Zeitraum.um(Reiter.TAG, tag), verlauf, tag, tag, nur = SONSTIGES, appVerborgen = Partnersuche::app).gesamt)
    }

    /** Die Liste bekannter Seiten steht nur als Prüfsumme im Code. */
    @Test
    fun bekannteSeitenNurAlsPruefsumme() {
        assertEquals("9c3ac886739d8082", Erotik.pruefsumme("beeg.com"))
        assertEquals(Erotik.pruefsumme("BEEG.com"), Erotik.pruefsumme("beeg.com"))
        assertTrue(Erotik.ist("beeg.com"))
        assertFalse(Erotik.ist("beispiel-ohne-alles.de"))
    }
}
