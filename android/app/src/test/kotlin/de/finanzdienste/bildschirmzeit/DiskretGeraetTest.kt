package de.finanzdienste.bildschirmzeit

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.work.Configuration
import androidx.work.WorkManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowUsageStatsManager
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Diskret auf einem nachgebauten Gerät: Erotikseiten und von Tobi
 * zusammengelegte Seiten nie mit Namen – weder im Widget noch in der
 * Statistik, und auch nicht mehr im Gespeicherten. Erfundene Seiten und Zeiten.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class DiskretGeraetTest {
    private val kontext = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val heute = LocalDate.of(2026, 11, 14)
    private val minute = 60_000L
    private val ff = "org.mozilla.firefox"

    private fun um(h: Int, m: Int = 0) = heute.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60 + m) * minute

    @Before
    fun geraet() {
        Netz.gesperrt = true
        try {
            WorkManager.initialize(kontext, Configuration.Builder().build())
        } catch (e: IllegalStateException) {
            // schon vom vorigen Test
        }
        Verlauf(kontext).ordner.deleteRecursively()
        Beobachtungen(kontext).loeschen()
        Verborgen(kontext).alleZeigen()
        val pm = shadowOf(kontext.packageManager)
        for ((paket, name) in listOf(ff to "Firefox", "com.beispiel.chat" to "Chat")) {
            pm.installPackage(PackageInfo().apply { packageName = paket; applicationInfo = ApplicationInfo().apply { packageName = paket; nonLocalizedLabel = name } })
            val k = ComponentName(paket, "$paket.Haupt")
            pm.addActivityIfNotPresent(k)
            pm.addIntentFilterForActivity(k, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        shadowOf(kontext.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), kontext.packageName, AppOpsManager.MODE_ALLOWED)
        shadowOf(AppWidgetManager.getInstance(kontext)).bindAppWidgetId(7, ComponentName(kontext, BildschirmzeitWidget::class.java))
        shadowOf(kontext.getSystemService(PowerManager::class.java)).turnScreenOn(true)
        Speicher(kontext).angemeldet = true
        Rechner.webLesen = { _, _, _ -> emptyList() }
    }

    @After
    fun aufraeumen() {
        Rechner.webLesen = Supabase::lesen
        Beobachtungen(kontext).loeschen()
        Verborgen(kontext).alleZeigen()
    }

    private fun benutzt(paket: String, von: Long, bis: Long) {
        val usm = shadowOf(kontext.getSystemService(UsageStatsManager::class.java))
        for ((typ, t) in listOf(UsageEvents.Event.ACTIVITY_RESUMED to von, UsageEvents.Event.ACTIVITY_PAUSED to bis)) {
            usm.addEvent(ShadowUsageStatsManager.EventBuilder.buildEvent().setEventType(typ).setTimeStamp(t).setPackage(paket).setClass("$paket.Haupt").build())
        }
    }

    private fun warten() {
        repeat(25) {
            Thread.sleep(30)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun beobachtungenText() = File(File(kontext.noBackupFilesDir, Beobachtungen.ORDNER), "beobachtungen.txt").readText()

    /** Beim ersten Lauf nach dem Update schreibt die Rechnung Gespeichertes von Erotikseiten um; das Widget zeigt nur „Firefox“. */
    @Test
    fun nachDemUpdateOhneNamen() {
        benutzt(ff, um(20), um(21))
        // So hatte es eine ältere Fassung gespeichert: mit Namen.
        val b = Beobachtungen(kontext)
        b.merken(Beobachtung(um(20), ff, "beispiel-porno.de"))
        b.merken(Beobachtung(um(20, 30), ff, "youtube.com"))
        val gestern = heute.minusDays(1)
        Verlauf(kontext).schreiben(Tag(gestern, sortiert(listOf(Posten(seitenSchluessel(ff, "beispiel-porno.de"), "beispiel-porno.de", 900L), Posten(ff, "Firefox", 60L))), fertig = true))
        Speicher(kontext).erotikStand = 0

        val e = Rechner.berechnen(kontext, netz = false, jetzt = um(21, 30))
        // Gleich lang: nach Name (sortiert).
        assertEquals(listOf("Firefox" to 30 * 60L, "youtube.com" to 30 * 60L), e.posten.map { it.name to it.sekunden })
        // Seit v35 zählt die umgeschriebene Erotikseite als unproduktiv (wie youtube.com).
        assertEquals(60 * 60L, e.unproduktiv)
        assertEquals(DISKRET_STAND, Speicher(kontext).erotikStand)
        // Gespeichert als diskrete Seite, der Name nur hinter dem Zeichen (für „Firefox“ antippen, seit v37).
        assertTrue(beobachtungenText().contains("\t?diskret:beispiel-porno.de"))
        assertFalse(beobachtungenText().contains("\tbeispiel-porno.de"))
        val alt = Verlauf(kontext).lesen(gestern)!!
        assertEquals(960L, alt.gesamt)
        assertTrue(alt.posten.none { "porno" in it.name })
        assertTrue(alt.posten.filter { "porno" in it.schluessel }.all { istDiskret(seiteVon(it.schluessel)?.second) })
        assertTrue(Verlauf(kontext).lesen(heute)!!.posten.filter { "porno" in it.schluessel }.all { istDiskret(seiteVon(it.schluessel)?.second) })
    }

    /** In der Statistik eine Seite antippen → „Unter „Firefox“ zusammenfassen“ → sie steht nie mehr mit Namen da. */
    @Test
    fun eineSeiteSelbstZusammenfassen() {
        // Ohne Erlaubnis rechnet die App selbst nichts in den Verlauf (sonst mit der echten Uhr) – wie in AppStatistikTest.
        shadowOf(kontext.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), kontext.packageName, AppOpsManager.MODE_IGNORED)
        Settings.Secure.putString(kontext.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "${kontext.packageName}/.WebseitenDienst")
        Verlauf(kontext).schreiben(
            Tag(heute, sortiert(listOf(Posten(seitenSchluessel(ff, "meine-seite.de"), "meine-seite.de", 1800L), Posten("com.beispiel.chat", "Chat", 600L))), fertig = false),
        )
        Beobachtungen(kontext).merken(Beobachtung(um(20), ff, "meine-seite.de"))
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.uhrStellen { um(21, 40) }
        a.findViewById<View>(R.id.reiter_tag).performClick()
        warten()
        val liste = a.findViewById<ViewGroup>(R.id.app_liste)
        fun namen() = (0 until liste.childCount).map { liste.getChildAt(it).findViewById<TextView>(R.id.name).text.toString() }
        assertTrue(namen().toString(), "meine-seite.de" in namen())
        (0 until liste.childCount).map { liste.getChildAt(it) }.first { it.findViewById<TextView>(R.id.name).text == "meine-seite.de" }.performClick()
        warten()
        val knopf = a.findViewById<Button>(R.id.seite_zusammenfassen)
        assertEquals(View.VISIBLE, knopf.visibility)
        assertEquals("Unter „Firefox“ zusammenfassen", knopf.text.toString())
        knopf.performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        warten()
        assertEquals(setOf("meine-seite.de"), Verborgen(kontext).eigene())
        assertTrue(namen().toString(), "meine-seite.de" !in namen() && "Firefox" in namen())
        // Seit v35 zählt sie dann wie „Sonstiges“ als unproduktiv (der Dialog sagt es).
        val schnitt = a.findViewById<TextView>(R.id.schnitt).text.toString()
        assertTrue(schnitt, schnitt.contains("davon unproduktiv: 30 Min."))
        assertTrue(beobachtungenText().contains("\t?diskret:meine-seite.de"))
        assertTrue(Verlauf(kontext).lesen(heute)!!.posten.single { "meine-seite" in it.schluessel }.schluessel == seitenSchluessel(ff, diskret("meine-seite.de")))
        // Die Karte „Diskret“ sagt es und kann es zurücknehmen (für die Zukunft).
        assertEquals("Von dir zusammengefasst: 1.", a.findViewById<TextView>(R.id.diskret_eigene).text.toString())
        val zeigen = a.findViewById<View>(R.id.diskret_wieder_zeigen)
        assertEquals(View.VISIBLE, zeigen.visibility)
        zeigen.performClick()
        warten()
        assertTrue(Verborgen(kontext).eigene().isEmpty())
        assertEquals(View.GONE, zeigen.visibility)
        // „Firefox“ selbst hat keinen solchen Knopf.
        (0 until liste.childCount).map { liste.getChildAt(it) }.first { it.findViewById<TextView>(R.id.name).text == "Firefox" }.performClick()
        warten()
        assertEquals(View.GONE, a.findViewById<View>(R.id.seite_zusammenfassen).visibility)
    }

    /**
     * Tobi, 27.11., auf die Frage, ob die diskreten Seiten als unproduktiv
     * zählen sollen: „Jo“. Der Dienst merkt sich eine Erotikseite nur als
     * „diskrete Seite ohne Namen“; die Rechnung zeigt sie bei „Firefox“ und
     * zählt sie als unproduktiv – eine Suche (auch ohne Namen) nicht. Ohne Netz.
     */
    @Test
    fun diskreteSeitenZaehlenAlsUnproduktiv() {
        benutzt(ff, um(20), um(21))
        val verborgen = Verborgen(kontext)::ist
        val b = Beobachtungen(kontext)
        b.merken(Beobachtung(um(20), ff, zuMerken(ff, Befund.Seite("beispiel-porno.de"), verborgen).second))
        b.merken(Beobachtung(um(20, 40), ff, zuMerken(ff, Befund.Keine, verborgen).second))
        val e = Rechner.berechnen(kontext, netz = false, jetzt = um(21, 30))
        assertEquals(listOf("Firefox" to 60 * 60L), e.posten.map { it.name to it.sekunden })
        assertEquals(40 * 60L, e.unproduktiv)
        // Im Widget unter „Unproduktiv“ nur „Firefox“ mit den 40 Minuten, unter „Produktiv“ der Rest.
        assertEquals(listOf("Firefox" to 40 * 60L), e.unproduktivPosten.map { it.name to it.sekunden })
        assertEquals(listOf("Firefox" to 20 * 60L), e.produktivPosten.map { it.name to it.sekunden })
        // Im Widget nirgends ein Name; gespeichert nur hinter dem Zeichen.
        assertTrue((e.posten + e.unproduktivPosten + e.produktivPosten).none { "porno" in it.name })
        assertTrue(beobachtungenText().contains("\t?diskret:beispiel-porno.de"))
        assertTrue(Verlauf(kontext).lesen(heute)!!.posten.none { "porno" in it.name })
    }

    /**
     * Tobi, 8.12.: „Ich würde innerhalb der App doch gern auf Firefox klicken
     * können und dort die Verteilung der pornseiten sehen“ – in der Statistik
     * „Firefox“ antippen: „Darin“ mit jeder Seite und ihrer Zeit; die Zeilen
     * führen nicht weiter. In der Liste steht keine. Ohne Netz.
     */
    @Test
    fun firefoxAntippenZeigtDieSeiten() {
        shadowOf(kontext.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), kontext.packageName, AppOpsManager.MODE_IGNORED)
        Verlauf(kontext).schreiben(
            Tag(
                heute,
                sortiert(
                    listOf(
                        Posten(seitenSchluessel(ff, diskret("beispiel-porno.de")), FIREFOX_NAME, 1800L),
                        Posten(seitenSchluessel(ff, diskret("anderes-beispiel.xxx")), FIREFOX_NAME, 600L),
                        Posten(seitenSchluessel(ff, OHNE_DOMAIN), FIREFOX_NAME, 300L),
                        Posten(seitenSchluessel(ff, "klein-beispiel.de"), "klein-beispiel.de", 180L),
                        Posten(ff, "Firefox", 120L),
                        Posten("com.beispiel.chat", "Chat", 900L),
                    ),
                ),
                fertig = false,
            ),
        )
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.uhrStellen { um(21, 40) }
        a.findViewById<View>(R.id.reiter_tag).performClick()
        warten()
        val liste = a.findViewById<ViewGroup>(R.id.app_liste)
        fun kinder() = (0 until liste.childCount).map { liste.getChildAt(it) }
        fun zeilen() = kinder().filter { it.findViewById<TextView>(R.id.name) != null }
        fun zeile(name: String) = zeilen().first { it.findViewById<TextView>(R.id.name).text == name }
        fun namen() = zeilen().map { it.findViewById<TextView>(R.id.name).text.toString() }
        fun zeiten() = zeilen().map { it.findViewById<TextView>(R.id.zeit).text.toString() }
        fun titel() = kinder().filter { it.id == R.id.teil_titel }.map { (it as TextView).text.toString() }
        assertEquals(listOf("Firefox", "Chat"), namen())
        assertTrue(titel().isEmpty())
        zeile("Firefox").performClick()
        warten()
        // Erst „Diskret“, dann „Übrige“ – Tobi, 8.12.: „Manche davon sind garkeine porno seiten“.
        assertEquals(listOf("Diskret", "Übrige"), titel())
        assertEquals(listOf("beispiel-porno.de", "anderes-beispiel.xxx", "Ohne Namen (Suche, neuer Tab, privat)", "klein-beispiel.de", "Firefox selbst"), namen())
        assertEquals(listOf("30 Min.", "10 Min.", "5 Min.", "3 Min.", "2 Min."), zeiten())
        assertEquals(listOf("klein-beispiel.de"), zeilen().filter { it.isClickable }.map { it.findViewById<TextView>(R.id.name).text.toString() })
        // Eine übrige Seite als diskret führen: Rückfrage, dann steht sie unter „Diskret“ – auch im Verlauf.
        zeile("klein-beispiel.de").performClick()
        val frage = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("„klein-beispiel.de“ als diskret führen?", shadowOf(frage).title.toString())
        frage.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        warten()
        assertEquals(setOf("klein-beispiel.de"), Verborgen(kontext).eigene())
        assertEquals(listOf("beispiel-porno.de", "anderes-beispiel.xxx", "klein-beispiel.de", "Ohne Namen (Suche, neuer Tab, privat)", "Firefox selbst"), namen())
        assertTrue(zeilen().none { it.isClickable })
        val diskretBis = kinder().indexOfFirst { it.id == R.id.teil_titel && (it as TextView).text == "Übrige" }
        assertTrue(kinder().indexOf(zeile("klein-beispiel.de")) < diskretBis)
        assertTrue(Verlauf(kontext).lesen(heute)!!.posten.any { it.schluessel == seitenSchluessel(ff, diskret("klein-beispiel.de")) })
        // Zurück zur Liste: wieder nur „Firefox“.
        a.findViewById<View>(R.id.alle_apps).performClick()
        warten()
        assertEquals(listOf("Firefox", "Chat"), namen())
        assertTrue(titel().isEmpty())
    }

    /**
     * Tobi, 28.12., zum zweiten Mal: „Was heißt diskret, name nicht gespeichert
     * nochmal.“ – im Jahr stand nur „Diskret, Name n…“. Jetzt „Bis 8.12., ohne
     * Namen“, und ein Tipp erklärt die Zeile. Gegen v42 rot.
     */
    @Test
    fun ohneNamenErklaertSich() {
        shadowOf(kontext.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), kontext.packageName, AppOpsManager.MODE_IGNORED)
        Verlauf(kontext).schreiben(
            Tag(
                heute,
                sortiert(
                    listOf(
                        Posten(seitenSchluessel(ff, diskret("beispiel-porno.de")), FIREFOX_NAME, 1800L),
                        // v35/v36: diskret, aber ohne Namen gespeichert.
                        Posten(seitenSchluessel(ff, DISKRET_DOMAIN), FIREFOX_NAME, 600L),
                        Posten(ff, "Firefox", 120L),
                    ),
                ),
                fertig = false,
            ),
        )
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.uhrStellen { um(21, 40) }
        a.findViewById<View>(R.id.reiter_tag).performClick()
        warten()
        val liste = a.findViewById<ViewGroup>(R.id.app_liste)
        fun zeilen() = (0 until liste.childCount).map { liste.getChildAt(it) }.filter { it.findViewById<TextView>(R.id.name) != null }
        fun zeile(name: String) = zeilen().first { it.findViewById<TextView>(R.id.name).text == name }
        zeile("Firefox").performClick()
        warten()
        assertEquals(listOf("beispiel-porno.de", "Bis 8.12., ohne Namen", "Firefox selbst"), zeilen().map { it.findViewById<TextView>(R.id.name).text.toString() })
        // Nur diese Zeile lässt sich antippen (die Seite mit Namen und „Firefox selbst“ nicht).
        assertEquals(listOf("Bis 8.12., ohne Namen"), zeilen().filter { it.isClickable }.map { it.findViewById<TextView>(R.id.name).text.toString() })
        // Bei großer Schrift zwei Zeilen statt „Bis 8.12., o…“; die Seiten bleiben einzeilig.
        assertEquals(listOf(1, 2, 1), zeilen().map { it.findViewById<TextView>(R.id.name).maxLines })
        zeile("Bis 8.12., ohne Namen").performClick()
        val erklaerung = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Bis 8.12., ohne Namen", shadowOf(erklaerung).title.toString())
        val text = shadowOf(erklaerung).message.toString()
        assertTrue(text, text.contains("vom 27.11. bis 8.12.") && text.contains("mit Absicht") && text.contains("Verlauf von Firefox"))
    }

    /** Eine Dating-App aus Androids Ereignissen steht im Widget nur unter „Sonstiges“. */
    @Test
    fun datingAppNurAlsSonstiges() {
        val pm = shadowOf(kontext.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = "com.tinder"; applicationInfo = ApplicationInfo().apply { packageName = "com.tinder"; nonLocalizedLabel = "Tinder" } })
        val k = ComponentName("com.tinder", "com.tinder.Haupt")
        pm.addActivityIfNotPresent(k)
        pm.addIntentFilterForActivity(k, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        benutzt("com.tinder", um(20), um(20, 20))
        benutzt("com.beispiel.chat", um(21), um(21, 10))
        val e = Rechner.berechnen(kontext, netz = false, jetzt = um(21, 30))
        assertEquals(listOf("Sonstiges" to 20 * 60L, "Chat" to 10 * 60L), e.posten.map { it.name to it.sekunden })
    }

    /** Eine beliebige App selbst unter „Sonstiges“ legen – und zurück. */
    @Test
    fun eineAppSelbstZusammenfassen() {
        shadowOf(kontext.getSystemService(AppOpsManager::class.java))
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), kontext.packageName, AppOpsManager.MODE_IGNORED)
        Verlauf(kontext).schreiben(
            Tag(heute, sortiert(listOf(Posten("com.beispiel.spiel", "Spiel", 1800L), Posten("com.beispiel.chat", "Chat", 600L))), fertig = false),
        )
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.uhrStellen { um(21, 40) }
        a.findViewById<View>(R.id.reiter_tag).performClick()
        warten()
        val liste = a.findViewById<ViewGroup>(R.id.app_liste)
        fun namen() = (0 until liste.childCount).map { liste.getChildAt(it).findViewById<TextView>(R.id.name).text.toString() }
        (0 until liste.childCount).map { liste.getChildAt(it) }.first { it.findViewById<TextView>(R.id.name).text == "Spiel" }.performClick()
        warten()
        val knopf = a.findViewById<Button>(R.id.seite_zusammenfassen)
        assertEquals("Unter „Sonstiges“ zusammenfassen", knopf.text.toString())
        knopf.performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        warten()
        assertEquals(setOf(Verborgen.APP + "com.beispiel.spiel"), Verborgen(kontext).eigene())
        assertEquals(listOf("Sonstiges", "Chat"), namen())
        // „Sonstiges“ selbst hat keinen solchen Knopf.
        (0 until liste.childCount).map { liste.getChildAt(it) }.first { it.findViewById<TextView>(R.id.name).text == "Sonstiges" }.performClick()
        warten()
        assertEquals(View.GONE, knopf.visibility)
        a.findViewById<View>(R.id.alle_apps).performClick()
        warten()
        // Der Verlauf bleibt bei Apps, wie er ist (Android kennt die App ohnehin); nur die Anzeige fasst zusammen.
        assertTrue(Verlauf(kontext).lesen(heute)!!.posten.any { it.schluessel == "com.beispiel.spiel" })
        a.findViewById<View>(R.id.diskret_wieder_zeigen).performClick()
        warten()
        assertEquals(listOf("Spiel", "Chat"), namen())
    }

    @Test
    fun alleDatenLoeschenNimmtDieEigeneListeMit() {
        Verborgen(kontext).hinzufuegen("meine-seite.de")
        assertTrue(Rechner.allesLoeschen(kontext, um(21)) { true })
        assertTrue(Verborgen(kontext).eigene().isEmpty())
    }
}
