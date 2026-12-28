package de.finanzdienste.bildschirmzeit

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Der App-Bildschirm: oben die Statistik (Tag, Woche, Monat aus dem Verlauf),
 * darunter einrichten, verbinden, Widget, Update, löschen. Das Widget öffnet
 * die App mit einem Ziel (Ziel.kt): STATISTIK zeigt den zuletzt gewählten
 * Reiter mit dem jetzigen Zeitraum, UPDATE stellt die Update-Karte nach oben.
 */
class MainActivity : Activity(), UpdateBeobachter {
    private lateinit var faeden: ExecutorService
    private lateinit var speicher: Speicher
    private lateinit var verlauf: Verlauf

    /** Zwischen onResume und onPause: Nur dann darf Androids Rückfrage zum Update kommen. */
    private var vorn = false

    /** Die Uhr der Statistik – nur Vorschau und Tests setzen eine feste (uhrStellen). */
    private var jetzt: () -> Long = { System.currentTimeMillis() }

    private var reiter = Reiter.WOCHE
    private lateinit var zeitraum: Zeitraum

    /** Alle, nur Produktives oder nur Unproduktives (Tobi, 27.11.) – gemerkt wie der Reiter, unabhängig vom Widget. */
    private var filter = WidgetFilter.ALLE

    /** „Heute“, als der Zeitraum gewählt wurde – über Mitternacht offen, rückt der jetzige Zeitraum mit. */
    private lateinit var gewaehltAm: LocalDate

    /** Das Widget hat die App wegen eines Updates geöffnet: die Update-Karte steht oben. */
    private var updateOben = false

    /** Zuletzt bekannt: Nutzungsdatenzugriff erlaubt? Sonst steht dessen Karte vor der Statistik. */
    private var erlaubt = true

    /** Die letzte Rechnung – für „Stand 21:40“ unter der Statistik. */
    private var letztes: Ergebnis? = null

    /** Nur das Ergebnis des neuesten Auftrags zeigen (Reiter schnell hintereinander getippt). */
    private var auftrag = 0

    /**
     * Eine App, per Tipp auf ihre Zeile gewählt: Die Statistik zeigt nur sie
     * (Zeit je Tag, Ø, Anteil), über Reiter und ‹ › hinweg, bis „Alle Apps“ oder
     * Zurück. Nur `schluessel` und `name` zählen.
     */
    private var appWahl: Posten? = null

    /** Wo die Liste stand, als die App gewählt wurde – „Alle Apps“ führt dorthin zurück. */
    private var listeScroll = 0

    /** Ein Tag, per Tipp auf einen Balken geöffnet: Zurück führt in diesen Zeitraum (null: Zurück schließt die App). */
    private var vomBalken: Zeitraum? = null

    /**
     * Zurück aus einem Tag vom Balken. Das Manifest setzt
     * enableOnBackInvokedCallback="true": Ab Android 13 kommt Zurück nur über
     * solche Rückrufe an, onBackPressed gar nicht (Lint GestureBackNavigation)
     * – auf 13 bis 15 wie auf Android 16. Darunter gibt es den Rückruf nicht,
     * dort schließt Zurück die App wie bisher.
     */
    internal val zurueckRuf: OnBackInvokedCallback? = if (Build.VERSION.SDK_INT >= 33) OnBackInvokedCallback { zurueckZumZeitraum() } else null
    private var zurueckAngemeldet = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        faeden = Executors.newCachedThreadPool()
        speicher = Speicher(this)
        verlauf = Verlauf(this)
        erlaubt = Nutzungsdaten.erlaubt(this)
        reiter = Reiter.von(speicher.reiter)
        filter = WidgetFilter.von(speicher.statistikFilter)
        gewaehltAm = heute()
        zeitraum = Zeitraum.um(reiter, gewaehltAm)

        val wurzel = findViewById<View>(R.id.wurzel)
        ViewCompat.setOnApplyWindowInsetsListener(wurzel) { v, insets ->
            val r = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(r.left, r.top, r.right, r.bottom)
            WindowInsetsCompat.CONSUMED
        }

        findViewById<Button>(R.id.schritt1_knopf).setOnClickListener { nutzungszugriffOeffnen() }
        findViewById<Button>(R.id.app_info).setOnClickListener {
            oeffnen(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
        findViewById<Button>(R.id.schritt3_knopf).setOnClickListener { widgetHinzufuegen() }
        findViewById<Button>(R.id.schritt4_knopf).setOnClickListener {
            einstellungOeffnen(listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS)))
        }
        findViewById<Button>(R.id.diskret_wieder_zeigen).setOnClickListener {
            Verborgen(this).alleZeigen()
            diskretZeigen()
            statistikNeu()
            faeden.execute { Aktualisierung.neuZeichnen(applicationContext) }
        }
        findViewById<Button>(R.id.update_knopf).setOnClickListener { updateKnopf(it.tag as? UpdateKnopf) }
        findViewById<Button>(R.id.update_knopf2).setOnClickListener { updateKnopf(it.tag as? UpdateKnopf) }
        findViewById<Button>(R.id.anrufe_knopf).setOnClickListener { anrufeKnopf() }
        findViewById<Button>(R.id.kontakte_knopf).setOnClickListener { kontakteKnopf() }
        findViewById<Button>(R.id.anrufer_knopf).setOnClickListener { anruferKnopf() }
        findViewById<Button>(R.id.anrufer_schluessel).setOnClickListener { schluesselHolen() }
        findViewById<Button>(R.id.loeschen).setOnClickListener { loeschenFragen() }
        versionZeigen(BuildConfig.VERSION_NAME)
        webZeilenAnlegen()
        statistikAnlegen()
        // Neu gebaut (Drehen, Hell/Dunkel nach Zeitplan): der Zeitraum, den Tobi gerade ansah.
        // Das Ziel gilt nur für eine neue Absicht des Widgets, nicht noch einmal beim Neubau.
        if (savedInstanceState == null || !zustandLesen(savedInstanceState)) zielBehandeln(intent)

        Aktualisierung.einplanen(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ZUSTAND_REITER, reiter.name)
        outState.putString(ZUSTAND_BIS, zeitraum.bis.toString())
        outState.putString(ZUSTAND_VON, zeitraum.von.toString())
        outState.putString(ZUSTAND_AM, gewaehltAm.toString())
        outState.putBoolean(ZUSTAND_UPDATE, updateOben)
        vomBalken?.let {
            outState.putString(ZUSTAND_BALKEN_REITER, it.reiter.name)
            outState.putString(ZUSTAND_BALKEN_BIS, it.bis.toString())
        }
        appWahl?.let {
            outState.putString(ZUSTAND_APP, it.schluessel)
            outState.putString(ZUSTAND_APP_NAME, it.name)
        }
    }

    /** Den gesicherten Zustand übernehmen; false, wenn er fehlt oder unlesbar ist. */
    private fun zustandLesen(b: Bundle): Boolean {
        val r = b.getString(ZUSTAND_REITER) ?: return false
        val bis = b.getString(ZUSTAND_BIS) ?: return false // das Ende: Eine Woche sind die sieben Tage bis dahin
        val am = b.getString(ZUSTAND_AM) ?: return false
        return try {
            reiter = Reiter.von(r)
            // Der Anfang mit: Ein im Jahr angetippter Monat beginnt am Ersten, nicht 30 Tage vor seinem Ende.
            zeitraum = Zeitraum.um(reiter, LocalDate.parse(bis)).let { z ->
                b.getString(ZUSTAND_VON)?.let { LocalDate.parse(it) }?.takeIf { it <= z.bis }?.let { z.copy(von = it) } ?: z
            }
            gewaehltAm = LocalDate.parse(am)
            updateOben = b.getBoolean(ZUSTAND_UPDATE)
            vomBalken = b.getString(ZUSTAND_BALKEN_BIS)?.let { Zeitraum.um(Reiter.von(b.getString(ZUSTAND_BALKEN_REITER)), LocalDate.parse(it)) }
            appWahl = b.getString(ZUSTAND_APP)?.let { Posten(it, b.getString(ZUSTAND_APP_NAME) ?: it, 0L) }
            zurueckPflegen()
            true
        } catch (e: DateTimeParseException) {
            false
        }
    }

    /** Das Widget tippt, während die App schon offen ist (singleTop): dann kommt das Ziel hier an. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        zielBehandeln(intent)
    }

    /** bildschirmzeit://ki#<Schlüssel> aus der Bewerbungszentrale – angenommen nur kurz nach „Claude-Schlüssel holen“. */
    private fun schluesselAusLink(intent: Intent?) {
        val daten = intent?.data ?: return
        if (daten.scheme != "bildschirmzeit" || daten.host != "ki") return
        setIntent(Intent(intent).setData(null)) // den Schlüssel nicht im Intent liegen lassen
        if (Anrufer.schluesselAnnehmen(speicher, daten.fragment, System.currentTimeMillis())) {
            Toast.makeText(this, R.string.ki_uebernommen, Toast.LENGTH_LONG).show()
            anruferZeigen()
            faeden.execute { Anrufer.nachholen(applicationContext) } // die Anrufe der letzten 30 Tage gleich mit
        }
    }

    /**
     * STATISTIK: der zuletzt gewählte Reiter (beim ersten Mal Woche) mit dem
     * Zeitraum von heute, ganz oben. UPDATE: die Update-Karte steht oben. Ohne
     * Ziel (vom Startbildschirm) bleibt alles, wie es ist.
     */
    private fun zielBehandeln(intent: Intent?) {
        schluesselAusLink(intent)
        when (intent?.getStringExtra(Ziel.EXTRA)) {
            Ziel.STATISTIK -> {
                updateOben = false
                reiter = Reiter.von(speicher.reiter)
                gewaehltAm = heute()
                zeitraum = Zeitraum.um(reiter, gewaehltAm)
                vomBalken = null
                appWahl = null
                zurueckPflegen()
            }
            Ziel.UPDATE -> updateOben = true
            else -> return
        }
        ordnen()
        findViewById<ScrollView>(R.id.wurzel).scrollTo(0, 0)
        statistikNeu()
    }

    override fun onResume() {
        super.onResume()
        vorn = true
        Selbstupdate.beobachter = this
        neuLaden()
        // Zurück aus „Unbekannte Apps installieren“: Die Karte zeigt gleich, ob es jetzt erlaubt ist.
        updateKarteNeu()
        anrufeZeigen()
        kontakteZeigen()
        anruferZeigen()
        updateFragen()
    }

    /**
     * Jedes Mal, wenn die App nach vorn kommt, GitHub fragen (höchstens alle 10
     * Minuten) und die Karte nachziehen. Bis v16 nur beim ersten Start: Kam die
     * App aus dem Hintergrund zurück, blieb die Karte beim alten Stand (Tobi,
     * 19.11., 16:44: auf 1.14, „Zuletzt nachgesehen: 13:52“, kein Knopf).
     */
    private fun updateFragen() {
        if (faeden.isShutdown) return
        faeden.execute {
            Selbstupdate.pruefenFuerApp(applicationContext)
            imVordergrund { updateKarteNeu() }
        }
    }

    override fun onPause() {
        vorn = false
        if (Selbstupdate.beobachter === this) Selbstupdate.beobachter = null
        super.onPause()
    }

    override fun onDestroy() {
        faeden.shutdown()
        super.onDestroy()
    }

    /**
     * Zurück: aus dem Tag in den Zeitraum, aus dem der Balken kam; sonst von
     * der einen App zu allen. false: nichts zu tun (die App schließt).
     */
    internal fun zurueckZumZeitraum(): Boolean {
        val z = vomBalken
        if (z == null) return alleAppsZeigen()
        vomBalken = null
        zurueckPflegen()
        reiter = z.reiter
        zeitraum = z
        statistikNeu()
        return true
    }

    /** Eine App angetippt: nur sie, im selben Zeitraum; die Statistik rückt nach oben ins Bild. */
    internal fun appWaehlen(p: Posten) {
        val wurzel = findViewById<ScrollView>(R.id.wurzel)
        if (appWahl == null) listeScroll = wurzel.scrollY
        appWahl = Posten(p.schluessel, p.name, 0L)
        zurueckPflegen()
        statistikNeu()
        val karte = findViewById<View>(R.id.statistik_karte)
        if (wurzel.scrollY > karte.top) wurzel.scrollTo(0, karte.top)
    }

    /** „Alle Apps“ (oder Zurück): wieder alle, die Liste dort, wo sie war. false: es war keine gewählt. */
    internal fun alleAppsZeigen(): Boolean {
        if (appWahl == null) return false
        appWahl = null
        zurueckPflegen()
        statistikNeu(nachher = { findViewById<ScrollView>(R.id.wurzel).post { findViewById<ScrollView>(R.id.wurzel).scrollTo(0, listeScroll) } })
        return true
    }

    /** Den Rückruf für Zurück nur anmelden, solange ein Tag vom Balken oder eine App offen ist – sonst schließt Zurück die App wie gewohnt. */
    private fun zurueckPflegen() {
        if (Build.VERSION.SDK_INT < 33) return
        val ruf = zurueckRuf ?: return
        val soll = vomBalken != null || appWahl != null
        if (soll == zurueckAngemeldet) return
        if (soll) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ruf)
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(ruf)
        }
        zurueckAngemeldet = soll
    }

    override fun updateGeaendert() {
        imVordergrund { updateKarteNeu() }
    }

    /** Androids Rückfrage „Möchtest du diese App aktualisieren?“ – nur, solange die App vorn ist. */
    override fun bestaetigen(absicht: Intent): Boolean {
        if (!vorn || isFinishing || isDestroyed) return false
        return try {
            startActivity(absicht)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    /** Erst was sofort geht (Erlaubnis, Widget, der Verlauf), dann im Hintergrund rechnen. */
    private fun neuLaden() {
        erlaubt = Nutzungsdaten.erlaubt(this)
        schritt1Zeigen(erlaubt)
        ordnen()
        schritt3Zeigen()
        schritt4Zeigen()
        val heute = heute()
        if (heute != gewaehltAm && zeitraum.enthaelt(gewaehltAm)) zeitraum = Zeitraum.um(reiter, heute)
        gewaehltAm = heute
        statistikNeu()
        faeden.execute {
            val ergebnis = try {
                Aktualisierung.fuerApp(applicationContext)
            } catch (e: RuntimeException) {
                android.util.Log.w(LOG, "Rechnung fehlgeschlagen", e)
                null
            }
            if (ergebnis != null) imVordergrund { zeigen(ergebnis) }
        }
    }

    /** Nach einer Rechnung: Erlaubnis, Stand der Web-Apps – und die Statistik neu aus dem Verlauf. */
    internal fun zeigen(e: Ergebnis) {
        letztes = e
        erlaubt = e.erlaubt
        schritt1Zeigen(e.erlaubt)
        ordnen()
        for (app in WebApp.entries) {
            val zeile = findViewById<LinearLayout>(R.id.web_liste).findViewWithTag<View>(app.schluessel) ?: continue
            zeile.findViewById<TextView>(R.id.stand).text = webStandText(e.web, app.schluessel, e.stand)
        }
        statistikNeu()
    }

    /**
     * Die Reihenfolge der Karten: Statistik oben, darunter die Einrichtung.
     * Ohne Erlaubnis zuerst deren Karte (ohne sie gibt es keine Zahlen), wegen
     * eines Updates geöffnet zuerst die Update-Karte.
     */
    private fun ordnen() {
        val inhalt = findViewById<LinearLayout>(R.id.inhalt)
        val update = findViewById<View>(R.id.update_karte)
        val erlaubnis = findViewById<View>(R.id.erlaubnis_karte)
        val reihe = buildList {
            add(findViewById<View>(R.id.kopf_titel))
            if (updateOben) add(update)
            if (!erlaubt) add(erlaubnis)
            add(findViewById<View>(R.id.statistik_karte))
            if (erlaubt) add(erlaubnis)
            add(findViewById<View>(R.id.web_karte))
            add(findViewById<View>(R.id.widget_karte))
            add(findViewById<View>(R.id.webseiten_karte))
            if (!updateOben) add(update)
            add(findViewById<View>(R.id.diskret_karte))
            add(findViewById<View>(R.id.anrufe_karte))
            add(findViewById<View>(R.id.kontakte_karte))
            add(findViewById<View>(R.id.anrufer_karte))
            add(findViewById<View>(R.id.loeschen))
            add(findViewById<View>(R.id.version))
        }
        if ((0 until inhalt.childCount).map { inhalt.getChildAt(it) } == reihe) return
        inhalt.removeAllViews()
        for (v in reihe) inhalt.addView(v)
    }

    /** Vorschau und Tests: eine feste Uhr – der Zeitraum beginnt dann bei deren „heute“. */
    internal fun uhrStellen(uhr: () -> Long) {
        jetzt = uhr
        gewaehltAm = heute()
        zeitraum = Zeitraum.um(reiter, gewaehltAm)
        statistikNeu()
    }

    private fun heute(): LocalDate = Instant.ofEpochMilli(jetzt()).atZone(ZoneId.systemDefault()).toLocalDate()

    private fun statistikAnlegen() {
        for ((id, r) in listOf(R.id.reiter_tag to Reiter.TAG, R.id.reiter_woche to Reiter.WOCHE, R.id.reiter_monat to Reiter.MONAT, R.id.reiter_jahr to Reiter.JAHR)) {
            findViewById<View>(id).setOnClickListener { reiterWaehlen(r) }
        }
        findViewById<View>(R.id.zurueck).setOnClickListener {
            zeitraum = zeitraum.vorher()
            statistikNeu()
        }
        findViewById<View>(R.id.weiter).setOnClickListener {
            if (zeitraum.hatNachher(heute())) zeitraum = zeitraum.nachher(heute())
            statistikNeu()
        }
        // Im Jahr steht jeder Balken für einen Monat: Ein Tipp öffnet ihn als Monat.
        findViewById<Balken>(R.id.balken).beiTipp = { tag -> if (reiter == Reiter.JAHR) monatZeigen(tag) else tagZeigen(tag) }
        findViewById<View>(R.id.alle_apps).setOnClickListener { alleAppsZeigen() }
        for ((id, f) in ANSICHT) findViewById<View>(id).setOnClickListener { filterWaehlen(f) }
    }

    /** Alle, nur Produktives oder nur Unproduktives gewählt: gemerkt, Zeitraum und Reiter bleiben. */
    internal fun filterWaehlen(f: WidgetFilter) {
        filter = f
        speicher.statistikFilter = f.name
        statistikNeu()
    }

    /** Ein Reiter von Hand gewählt: gemerkt, und der Zeitraum um den letzten gezeigten Tag (nie nach heute). */
    private fun reiterWaehlen(r: Reiter) {
        speicher.reiter = r.name
        val tag = minOf(zeitraum.bis, heute())
        reiter = r
        zeitraum = Zeitraum.um(r, tag)
        vomBalken = null
        zurueckPflegen()
        statistikNeu()
    }

    /**
     * Ein Balken angetippt: dieser Tag im Reiter Tag (gemerkt wird nur ein von
     * Hand gewählter Reiter). Zurück führt in die Woche bzw. den Monat davor.
     */
    internal fun tagZeigen(tag: LocalDate) {
        if (reiter != Reiter.TAG) vomBalken = zeitraum
        reiter = Reiter.TAG
        zeitraum = Zeitraum.um(Reiter.TAG, tag)
        zurueckPflegen()
        statistikNeu()
    }

    /**
     * Ein Monat im Jahr angetippt: genau dieser Monat im Reiter Monat („1.–30.
     * Nov.“, der jetzige bis heute) – der Balken war sein Ø, nicht die 30 Tage
     * bis zu seinem Ende. Zurück führt ins Jahr.
     */
    internal fun monatZeigen(monat: LocalDate) {
        vomBalken = zeitraum
        reiter = Reiter.MONAT
        zeitraum = Zeitraum(Reiter.MONAT, monat.withDayOfMonth(1), minOf(monat.withDayOfMonth(monat.lengthOfMonth()), heute()))
        zurueckPflegen()
        statistikNeu()
    }

    /** Den Zeitraum aus dem Verlauf lesen (im Hintergrund: bis zu gut 370 kleine Dateien im Jahr) und zeigen. */
    internal fun statistikNeu(nachher: (() -> Unit)? = null) {
        if (faeden.isShutdown) return
        val z = zeitraum
        val nur = appWahl?.schluessel
        val f = filter
        val heute = heute()
        val nr = ++auftrag
        faeden.execute {
            // Sieben Tage vor dem Zeitraum dazu: für die 7-Tage-Linie am Anfang und den Vergleich mit der Woche davor.
            val tage = verlauf.lesen(z.von.minusDays(7), minOf(z.bis, heute))
            val v = Verborgen(applicationContext)
            val a = auswerten(z, tage, heute, verlauf.erster(), nur, v::ist, v::app, Unproduktiv(applicationContext)::ist, f)
            imVordergrund {
                if (nr == auftrag) {
                    statistikZeigen(a)
                    nachher?.invoke()
                }
            }
        }
    }

    internal fun statistikZeigen(a: Auswertung) {
        val z = a.zeitraum
        findViewById<View>(R.id.reiter_tag).isSelected = z.reiter == Reiter.TAG
        findViewById<View>(R.id.reiter_woche).isSelected = z.reiter == Reiter.WOCHE
        findViewById<View>(R.id.reiter_monat).isSelected = z.reiter == Reiter.MONAT
        findViewById<View>(R.id.reiter_jahr).isSelected = z.reiter == Reiter.JAHR
        for ((id, f) in ANSICHT) findViewById<View>(id).isSelected = a.filter == f
        findViewById<TextView>(R.id.zeitraum_titel).text = zeitraumTitel(z, a.heute)
        findViewById<View>(R.id.zurueck).isEnabled = z.hatVorher(a.datenSeit)
        findViewById<View>(R.id.weiter).isEnabled = z.hatNachher(a.heute)

        val ohneAlles = a.datenSeit == null
        findViewById<TextView>(R.id.gesamt).text = if (ohneAlles && !erlaubt) getString(R.string.strich) else gesamtText(a)
        textSetzen(R.id.schnitt, schnittText(a))
        val balken = findViewById<Balken>(R.id.balken)
        if (z.reiter != Reiter.TAG && !ohneAlles) {
            balken.visibility = View.VISIBLE
            if (z.reiter == Reiter.JAHR) balken.setzen(a.monate, a.heute, monate = true) else balken.setzen(a.tage, a.heute, a.trend)
        } else {
            balken.visibility = View.GONE
        }
        textSetzen(R.id.luecken, lueckenText(a))

        // Eine App gewählt: oben ihr Name, die Liste weg (die Balken sind ihre Verteilung).
        val gewaehlt = appWahl?.takeIf { it.schluessel == a.nur }
        // Eine App gewählt: die Schalter weg (sie folgt der Ansicht, aus der sie kam); zurück heißt dann „Alle produktiven“ usw.
        findViewById<View>(R.id.ansicht).visibility = if (gewaehlt != null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.alle_apps).setText(
            when (a.filter) {
                WidgetFilter.ALLE -> R.string.alle_apps
                WidgetFilter.PRODUKTIV -> R.string.alle_produktiven
                WidgetFilter.UNPRODUKTIV -> R.string.alle_unproduktiven
            },
        )
        val kopf = findViewById<View>(R.id.app_kopf)
        val liste = findViewById<LinearLayout>(R.id.app_liste)
        liste.removeAllViews()
        val dichte = resources.displayMetrics.density
        if (gewaehlt != null) {
            // Der Name aus dem Zeitraum (der jüngste), sonst der beim Antippen.
            val name = a.apps.firstOrNull()?.name ?: gewaehlt.name
            kopf.visibility = View.VISIBLE
            findViewById<ImageView>(R.id.app_kopf_symbol).setImageBitmap(Symbole.bild(this, Posten(gewaehlt.schluessel, name, 0L), (28 * dichte).roundToInt()))
            findViewById<TextView>(R.id.app_kopf_name).text = name
            // Was darin steckt – nur hier, nie im Widget: erst „Diskret“ (Firefox: Erotik- und Dating-Seiten mit Namen;
            // Sonstiges: die Apps), dann „Übrige“. Eine übrige Seite lässt sich mit einem Tipp als diskret führen.
            val zeigen = a.teile.any { it.name != name }
            liste.visibility = if (zeigen) View.VISIBLE else View.GONE
            if (zeigen) {
                val px = (30 * dichte).roundToInt()
                if (a.diskreteTeile.isNotEmpty()) {
                    liste.addView(titelFuer(R.string.teil_diskret, liste))
                    for (p in a.diskreteTeile) liste.addView(zeileFuer(p, a.gesamt, px, liste, if (ohneNamenDiskret(p)) ({ ohneNamenErklaeren() }) else null))
                }
                if (a.uebrigeTeile.isNotEmpty()) {
                    liste.addView(titelFuer(if (a.diskreteTeile.isEmpty()) R.string.teile_titel else R.string.teil_uebrige, liste))
                    for (p in a.uebrigeTeile) liste.addView(zeileFuer(p, a.gesamt, px, liste, markierbar(p)?.let { d -> { diskretFragen(d) } }))
                }
            }
            // Eine Seite lässt sich zu „Firefox“ legen, eine App unter „Sonstiges“ – nicht die beiden selbst.
            val knopf = findViewById<Button>(R.id.seite_zusammenfassen)
            knopf.visibility = if (gewaehlt.schluessel != SONSTIGES && gewaehlt.schluessel !in FIREFOXE) View.VISIBLE else View.GONE
            knopf.setText(if (gewaehlt.schluessel.startsWith(WEBSEITE)) R.string.seite_zusammenfassen else R.string.app_zusammenfassen)
            knopf.setOnClickListener { zusammenfassenFragen(gewaehlt.schluessel, name) }
            // Jeder Eintrag lässt sich als unproduktiv zählen oder nicht – gilt für Widget und Statistik.
            val umstellen = findViewById<Button>(R.id.unproduktiv_umstellen)
            umstellen.visibility = View.VISIBLE
            umstellen.setText(if (a.nurUnproduktiv) R.string.unproduktiv_nein else R.string.unproduktiv_ja)
            umstellen.setOnClickListener { unproduktivUmstellen(gewaehlt.schluessel) }
        } else {
            kopf.visibility = View.GONE
            findViewById<View>(R.id.seite_zusammenfassen).visibility = View.GONE
            findViewById<View>(R.id.unproduktiv_umstellen).visibility = View.GONE
            liste.visibility = View.VISIBLE
            val symbolPx = (30 * dichte).roundToInt()
            for (p in a.apps) liste.addView(zeileFuer(p, a.gesamt, symbolPx, liste) { appWaehlen(p) })
        }
        textSetzen(R.id.statistik_hinweis, hinweis(a))
    }

    /** Eine Zeile der Liste: Symbol, Name, Zeit, Anteil an `gesamt`; ohne `beiTipp` nicht antippbar (die Teile unter „Darin“). */
    private fun zeileFuer(p: Posten, gesamt: Long, symbolPx: Int, liste: LinearLayout, beiTipp: (() -> Unit)?): View {
        val zeile = LayoutInflater.from(this).inflate(R.layout.zeile_app, liste, false)
        zeile.findViewById<ImageView>(R.id.symbol).setImageBitmap(Symbole.bild(this, p, symbolPx))
        zeile.findViewById<TextView>(R.id.name).text = p.name
        // „Bis 8.12., ohne Namen“ ganz – bei großer Schrift in zwei Zeilen statt „Bis 8.12., o…“.
        if (ohneNamenDiskret(p)) zeile.findViewById<TextView>(R.id.name).maxLines = 2
        zeile.findViewById<TextView>(R.id.zeit).text = dauerText(p.sekunden)
        val anteil = anteilText(p.sekunden, gesamt)
        zeile.findViewById<TextView>(R.id.anteil).text = anteil
        val seite = if (istWebseite(p.schluessel) && p.schluessel != SONSTIGES) ", Webseite" else ""
        zeile.contentDescription = "${p.name}$seite, ${dauerText(p.sekunden)}, $anteil"
        if (beiTipp != null) zeile.setOnClickListener { beiTipp() } else zeile.isClickable = false
        return zeile
    }

    /** Eine Überschrift unter „Darin“ („Diskret“, „Übrige“). */
    private fun titelFuer(text: Int, liste: LinearLayout): View =
        LayoutInflater.from(this).inflate(R.layout.zeile_titel, liste, false).also { (it as TextView).setText(text) }

    /**
     * Eine übrige Seite unter „Darin“ als diskret führen (Tobi, 8.12.: „Manche
     * davon sind garkeine porno seiten“ – und manche Pornoseite erkannte die
     * App nicht): nach Rückfrage wie „Unter „Firefox“ zusammenfassen“; die
     * Statistik bleibt bei „Firefox“.
     */
    private fun diskretFragen(domain: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.diskret_fragen_titel, domain))
            .setMessage(R.string.diskret_fragen_text)
            .setPositiveButton(R.string.diskret_fragen_ja) { _, _ -> diskretFuehren(domain) }
            .setNegativeButton(R.string.abbrechen, null)
            .show()
    }

    /**
     * „Bis 8.12., ohne Namen“ angetippt: was das ist – Tobi, 28.12., zum
     * zweiten Mal: „Was heißt diskret, name nicht gespeichert nochmal.“
     */
    private fun ohneNamenErklaeren() {
        AlertDialog.Builder(this)
            .setTitle(DISKRET_OHNE_NAMEN)
            .setMessage(R.string.diskret_ohne_namen_text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    internal fun diskretFuehren(domain: String) {
        val ctx = applicationContext
        faeden.execute {
            Aktualisierung.allein {
                Verborgen(ctx).hinzufuegen(domain)
                diskretMachen(ctx) { it == domain }
            }
            Aktualisierung.neuZeichnen(ctx)
            imVordergrund {
                Toast.makeText(this, getString(R.string.diskret_gefuehrt, domain), Toast.LENGTH_SHORT).show()
                statistikNeu()
                diskretZeigen()
            }
        }
    }

    /** Der leise Satz unten in der Statistik. */
    private fun hinweis(a: Auswertung): String? {
        val e = letztes
        // Nur Produktives oder Unproduktives, und davon nichts im Zeitraum.
        val leer = filterLeerText(a)
        return when {
            !erlaubt -> getString(R.string.statistik_ohne_erlaubnis)
            leer != null -> leer
            a.nur == null && a.zeitraum.reiter == Reiter.TAG && a.belegt == 1 && a.apps.isEmpty() ->
                getString(if (a.zeitraum.von == a.heute) R.string.heute_leer else R.string.tag_leer)
            e == null || !a.zeitraum.enthaelt(a.heute) -> null
            e.web.verbunden && (a.nur == null || a.nur == CHROME || a.nur == FIREFOX) -> "${browserOhneText(a.nur)}. ${statistikStand(e)}."
            else -> "${statistikStand(e)}."
        }
    }

    private fun textSetzen(id: Int, text: String?) {
        val v = findViewById<TextView>(id)
        v.text = text.orEmpty()
        v.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun schritt1Zeigen(erlaubt: Boolean) {
        findViewById<TextView>(R.id.schritt1_titel).setText(if (erlaubt) R.string.schritt1_fertig else R.string.schritt1_titel)
        findViewById<TextView>(R.id.schritt1_text).setText(if (erlaubt) R.string.schritt1_text_fertig else R.string.schritt1_text)
        val sichtbar = if (erlaubt) View.GONE else View.VISIBLE
        findViewById<View>(R.id.schritt1_knopf).visibility = sichtbar
        findViewById<View>(R.id.schritt1_hinweis).visibility = sichtbar
        findViewById<View>(R.id.app_info).visibility = sichtbar
    }

    private fun schritt3Zeigen() {
        val da = Aktualisierung.widgetIds(this).isNotEmpty()
        findViewById<TextView>(R.id.schritt3_titel).setText(if (da) R.string.schritt3_fertig else R.string.schritt3_titel)
        findViewById<TextView>(R.id.schritt3_text).setText(if (da) R.string.schritt3_text_fertig else R.string.schritt3_text)
        findViewById<View>(R.id.schritt3_knopf).visibility = if (da) View.GONE else View.VISIBLE
        if (da) findViewById<View>(R.id.schritt3_anleitung).visibility = View.GONE
    }

    /**
     * Schritt 4, freiwillig: Webseiten in Firefox einzeln. Aus: was es tut, der
     * Knopf zur Eingabehilfe und die Klickfolge. An: ob der Dienst läuft und
     * welche Seite er zuletzt erkannt hat (aus den eigenen Beobachtungen).
     */
    internal fun schritt4Zeigen() {
        val an = WebseitenStatus.eingeschaltet(this)
        findViewById<TextView>(R.id.schritt4_titel).setText(if (an) R.string.schritt4_fertig else R.string.schritt4_titel)
        findViewById<TextView>(R.id.schritt4_text).setText(if (an) R.string.schritt4_text_fertig else R.string.schritt4_text)
        findViewById<Button>(R.id.schritt4_knopf).setText(if (an) R.string.schritt4_knopf_fertig else R.string.schritt4_knopf)
        findViewById<View>(R.id.schritt4_anleitung).visibility = if (an) View.GONE else View.VISIBLE
        val stand = when {
            !an -> null
            !WebseitenStatus.laeuft(this) -> getString(R.string.schritt4_haengt)
            else -> zuletztText(Beobachtungen(this), jetzt())
        }
        textSetzen(R.id.schritt4_stand, stand)
        diskretZeigen()
    }

    /** Die Karte „Diskret“: was nie mit Namen erscheint, wie viel Tobi selbst dazugelegt hat, „Wieder einzeln zeigen“. */
    internal fun diskretZeigen() {
        val eigene = Verborgen(this).eigene().size
        textSetzen(R.id.diskret_eigene, if (eigene == 0) null else getString(R.string.diskret_eigene, eigene))
        findViewById<View>(R.id.diskret_wieder_zeigen).visibility = if (eigene > 0) View.VISIBLE else View.GONE
    }

    /** Den gewählten Eintrag andersherum als unproduktiv zählen; Statistik und Widget neu. */
    private fun unproduktivUmstellen(schluessel: String) {
        val ctx = applicationContext
        findViewById<View>(R.id.unproduktiv_umstellen).isEnabled = false
        faeden.execute {
            Unproduktiv(ctx).umstellen(schluessel)
            Aktualisierung.neuZeichnen(ctx)
            imVordergrund {
                findViewById<View>(R.id.unproduktiv_umstellen).isEnabled = true
                statistikNeu()
            }
        }
    }

    /**
     * Eine Seite zu „Firefox“ oder eine App unter „Sonstiges“ legen – nach
     * Rückfrage (bei einer Seite wird ihr Name dabei auch aus dem Verlauf gelöscht).
     */
    private fun zusammenfassenFragen(schluessel: String, name: String) {
        val seite = schluessel.startsWith(WEBSEITE)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.seite_zusammenfassen_titel, name))
            .setMessage(if (seite) R.string.seite_zusammenfassen_text else R.string.app_zusammenfassen_text)
            .setPositiveButton(R.string.seite_zusammenfassen_ja) { _, _ -> zusammenfassen(schluessel, name) }
            .setNegativeButton(R.string.abbrechen, null)
            .show()
    }

    /**
     * Merken; bei einer Seite die Namen aus Verlauf und Beobachtungen löschen
     * (unter der Sperre der Rechnung). Widget neu, zurück zu allen Apps.
     */
    internal fun zusammenfassen(schluessel: String, name: String) {
        val ctx = applicationContext
        val domain = schluessel.takeIf { it.startsWith(WEBSEITE) }?.removePrefix(WEBSEITE)
        faeden.execute {
            Aktualisierung.allein {
                if (domain != null) {
                    Verborgen(ctx).hinzufuegen(domain)
                    diskretMachen(ctx) { it == domain }
                } else {
                    Verborgen(ctx).hinzufuegen(Verborgen.APP + schluessel)
                }
            }
            Aktualisierung.neuZeichnen(ctx)
            imVordergrund {
                Toast.makeText(this, getString(if (domain != null) R.string.seite_zusammengefasst else R.string.app_zusammengefasst, name), Toast.LENGTH_SHORT).show()
                alleAppsZeigen()
                diskretZeigen()
            }
        }
    }

    /**
     * „Läuft. Zuletzt erkannt: spiegel.de in Firefox, 19:46; in Chrome noch
     * keine Seite.“ – je Browser, damit man sieht, ob beide gelesen werden.
     */
    private fun zuletztText(b: Beobachtungen, jetzt: Long): String {
        val teile = listOf("Firefox" to FIREFOXE, "Chrome" to CHROMES).map { (name, pakete) ->
            b.zuletztErkannt(pakete, Verborgen(this)::ist)?.let { "${it.domain} in $name, ${zeitpunktText(it.zeit, jetzt)}" } ?: "in $name noch keine Seite"
        }
        val zuletzt = if (teile.all { it.startsWith("in ") }) getString(R.string.schritt4_noch_nichts) else getString(R.string.schritt4_zuletzt, teile.joinToString("; "))
        val heute = Instant.ofEpochMilli(jetzt).atZone(ZoneId.systemDefault()).toLocalDate()
        return listOfNotNull(zuletzt, aufschluesselungText(b.aufschluesselung(heute))).joinToString("\n")
    }

    private fun webZeilenAnlegen() {
        val liste = findViewById<LinearLayout>(R.id.web_liste)
        for (app in WebApp.entries) {
            val z = LayoutInflater.from(this).inflate(R.layout.zeile_web, liste, false)
            z.tag = app.schluessel
            z.findViewById<ImageView>(R.id.symbol).setImageResource(app.symbol)
            z.findViewById<TextView>(R.id.name).text = app.anzeigename
            z.findViewById<TextView>(R.id.stand).text = "…"
            z.findViewById<Button>(R.id.verbinden).setOnClickListener { verbinden(app, it) }
            liste.addView(z)
        }
    }

    /** Erst sicherstellen, dass Supabase die Kennung kennt – dann die Web-App mit dem Link öffnen. */
    private fun verbinden(app: WebApp, knopf: View) {
        knopf.isEnabled = false
        faeden.execute {
            val kennung = speicher.kennung
            val bereit = speicher.angemeldet || try {
                Supabase.anmelden(kennung).also { if (it) speicher.angemeldet = true }
            } catch (e: IOException) {
                false
            }
            imVordergrund {
                knopf.isEnabled = true
                if (bereit) {
                    versuchen(verbindenAbsichten(app.link(kennung), app.browser))
                } else {
                    Toast.makeText(this, R.string.verbinden_ohne_netz, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Möglichst gleich auf der Seite dieser App, sonst die Liste, sonst App-Info. */
    private fun nutzungszugriffOeffnen() = einstellungOeffnen(
        listOf(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, "package:$packageName".toUri()),
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()),
        ),
    )

    private fun einstellungOeffnen(versuche: List<Intent>) {
        for (intent in versuche) {
            try {
                startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // nächster Versuch
            } catch (e: SecurityException) {
                // nächster Versuch
            }
        }
    }

    private fun widgetHinzufuegen() {
        val awm = AppWidgetManager.getInstance(this)
        val angefragt = awm.isRequestPinAppWidgetSupported &&
            awm.requestPinAppWidget(ComponentName(this, BildschirmzeitWidget::class.java), null, null)
        if (!angefragt) findViewById<View>(R.id.schritt3_anleitung).visibility = View.VISIBLE
    }

    /** `version`: nur die Vorschau (AppVorschauTest) setzt eine feste, damit die Bilder nicht an der Laufnummer hängen. */
    internal fun versionZeigen(version: String) {
        findViewById<TextView>(R.id.version).text = getString(R.string.version, version)
    }

    /** Die Update-Karte nach dem Stand von Selbstupdate (im Hintergrund gelesen: Android fragen dauert). */
    private fun updateKarteNeu() {
        if (faeden.isShutdown) return
        faeden.execute {
            val anzeige = UpdateRegeln.anzeige(Selbstupdate.lage(applicationContext))
            imVordergrund { updateZeigen(anzeige) }
        }
    }

    internal fun updateZeigen(a: UpdateAnzeige) {
        findViewById<View>(R.id.update_karte).visibility = View.VISIBLE
        findViewById<TextView>(R.id.update_titel).text = a.titel
        findViewById<TextView>(R.id.update_text).text = a.text
        knopfZeigen(findViewById(R.id.update_knopf), a.knopf)
        knopfZeigen(findViewById(R.id.update_knopf2), a.zweiter)
        textSetzen(R.id.update_diagnose, a.diagnose)
        if (updateOben) findViewById<ScrollView>(R.id.wurzel).scrollTo(0, 0)
    }

    private fun knopfZeigen(knopf: Button, was: UpdateKnopf?) {
        knopf.tag = was
        knopf.visibility = if (was == null) View.GONE else View.VISIBLE
        knopf.text = was?.text.orEmpty()
        knopf.isEnabled = was != UpdateKnopf.WARTEN
    }

    private fun updateKnopf(knopf: UpdateKnopf?) {
        when (knopf) {
            UpdateKnopf.EINRICHTEN -> einstellungOeffnen(installQuelleAbsichten(packageName))
            UpdateKnopf.SPERRE -> einstellungOeffnen(sperreAbsichten())
            UpdateKnopf.INSTALLIEREN, UpdateKnopf.NOCHMAL -> {
                findViewById<Button>(R.id.update_knopf).isEnabled = false
                findViewById<Button>(R.id.update_knopf2).isEnabled = false
                faeden.execute { Selbstupdate.jetztInstallieren(applicationContext) }
            }
            UpdateKnopf.BROWSER -> oeffnen(Intent(Intent.ACTION_VIEW, NeueVersion.APK.toUri()))
            UpdateKnopf.WARTEN, null -> Unit
        }
    }

    /** Die Karte „Anrufe für die Bewerbungszentrale“: geteilt (mit letztem Melden) oder nicht, dazu der passende Knopf. */
    internal fun anrufeZeigen() {
        val an = speicher.anrufeTeilen && Anrufe.erlaubt(this)
        val zuletzt = speicher.anrufeGemeldet
        textSetzen(
            R.id.anrufe_stand,
            when {
                !an -> null
                zuletzt <= 0L -> getString(R.string.anrufe_an_noch_nicht)
                else -> getString(R.string.anrufe_an, anrufeZeit(zuletzt))
            },
        )
        findViewById<Button>(R.id.anrufe_knopf).setText(if (an) R.string.anrufe_aus else R.string.anrufe_freigeben)
    }

    private fun anrufeZeit(ms: Long): String {
        val z = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        return if (z.toLocalDate() == heute()) z.format(DateTimeFormatter.ofPattern("HH:mm")) else z.format(DateTimeFormatter.ofPattern("dd.MM., HH:mm"))
    }

    /** Freigeben (Androids Abfrage, falls nötig) oder „Nicht mehr teilen“. */
    private fun anrufeKnopf() {
        if (speicher.anrufeTeilen && Anrufe.erlaubt(this)) {
            faeden.execute {
                Anrufe.nichtMehrTeilen(applicationContext)
                imVordergrund {
                    Toast.makeText(this, R.string.anrufe_geloescht, Toast.LENGTH_LONG).show()
                    anrufeZeigen()
                }
            }
            return
        }
        if (Anrufe.erlaubt(this)) anrufeAn() else requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), ANRUFE_FRAGE)
    }

    /** Freigegeben: gleich einmal melden (ohne Netz beim nächsten Lauf) und die Karte nachziehen. */
    private fun anrufeAn() {
        speicher.anrufeTeilen = true
        speicher.anrufeLoeschenOffen = false
        speicher.anrufeGemeldet = 0L
        anrufeZeigen()
        faeden.execute {
            Anrufe.imTakt(applicationContext)
            imVordergrund { anrufeZeigen() }
        }
    }

    /** Die Karte „Kontakte aus den Bewerbungen“: an (wann zuletzt geholt, wie viele angelegt und umbenannt) oder aus. */
    internal fun kontakteZeigen() {
        val an = speicher.kontakteBenennen && Kontakte.erlaubt(this)
        val zuletzt = speicher.kontakteGeholt
        textSetzen(
            R.id.kontakte_stand,
            when {
                !an -> null
                zuletzt <= 0L -> getString(R.string.kontakte_an_noch_nicht)
                else -> getString(R.string.kontakte_an, anrufeZeit(zuletzt), speicher.kontakteAngelegt.size, speicher.kontakteUmbenannt.size, speicher.kontakteGeloescht.size) +
                    (speicher.kontakteFehler?.let { "\n" + getString(R.string.kontakte_fehler, it) } ?: "")
            },
        )
        findViewById<Button>(R.id.kontakte_knopf).setText(if (an) R.string.kontakte_aus else R.string.kontakte_freigeben)
    }

    /** Freigeben (Androids Abfrage, falls nötig) oder „Nicht mehr benennen“. */
    private fun kontakteKnopf() {
        if (speicher.kontakteBenennen && Kontakte.erlaubt(this)) {
            faeden.execute {
                Kontakte.zuruecknehmen(applicationContext)
                imVordergrund {
                    Toast.makeText(this, R.string.kontakte_zurueck, Toast.LENGTH_LONG).show()
                    kontakteZeigen()
                }
            }
            return
        }
        if (Kontakte.erlaubt(this)) {
            kontakteAn()
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS), KONTAKTE_FRAGE)
        }
    }

    /** Freigegeben: gleich holen und benennen (ohne Netz beim nächsten Lauf) und die Karte nachziehen. */
    private fun kontakteAn() {
        speicher.kontakteBenennen = true
        speicher.kontakteGeholt = 0L
        speicher.kontakteAngewandt = null
        kontakteZeigen()
        faeden.execute {
            Kontakte.imTakt(applicationContext)
            imVordergrund { kontakteZeigen() }
        }
    }

    /** Die Karte „Anrufer erkennen“: an (für wie viele Bewerbungen, mit oder ohne Claude-Schlüssel) oder aus. */
    internal fun anruferZeigen() {
        val an = speicher.anruferErkennen && Anrufer.erlaubt(this)
        val akten = Anrufer.akten(speicher.kontakteListe).size
        textSetzen(
            R.id.anrufer_stand,
            when {
                !an -> null
                akten == 0 -> getString(R.string.anrufer_noch_keine)
                speicher.kiSchluessel != null && Anrufer.pausiert(speicher, System.currentTimeMillis()) ->
                    getString(R.string.anrufer_stand_pause, speicher.kiFehler.orEmpty(), Anrufer.uhr(speicher.kiPause), speicher.nachschlagOffen.size, akten)
                speicher.kiSchluessel != null -> getString(R.string.anrufer_stand_mit, akten)
                else -> getString(R.string.anrufer_stand_ohne, akten)
            },
        )
        findViewById<Button>(R.id.anrufer_knopf).setText(if (an) R.string.anrufer_aus else R.string.anrufer_freigeben)
        // auch, wenn Claude den Schlüssel gerade ablehnt: dann gibt Tobi einfach einen neuen
        val schluesselFehlt = speicher.kiSchluessel == null || Anrufer.pausiert(speicher, System.currentTimeMillis())
        findViewById<Button>(R.id.anrufer_schluessel).visibility = if (an && schluesselFehlt) View.VISIBLE else View.GONE
    }

    /** Freigeben (Androids Abfrage, falls nötig) oder „Nicht mehr erkennen“. */
    private fun anruferKnopf() {
        if (speicher.anruferErkennen && Anrufer.erlaubt(this)) {
            speicher.anruferErkennen = false
            speicher.nachschlagOffen = emptyMap()
            anruferZeigen()
            return
        }
        val fehlt = Anrufer.erlaubnisse().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (fehlt.isEmpty()) anruferAn() else requestPermissions(fehlt.toTypedArray(), ANRUFER_FRAGE)
    }

    private fun anruferAn() {
        speicher.anruferErkennen = true
        speicher.kontakteGeholt = 0L // die Briefings gleich holen
        anruferZeigen()
        faeden.execute {
            Kontakte.imTakt(applicationContext)
            Anrufer.nachholen(applicationContext)
            imVordergrund { anruferZeigen() }
        }
    }

    /** Öffnet die Bewerbungszentrale (Firefox), die fragt, ob sie den Claude-Schlüssel geben soll; er kommt über bildschirmzeit://ki zurück. */
    private fun schluesselHolen() {
        speicher.kiAngefragt = System.currentTimeMillis()
        versuchen(verbindenAbsichten(Anrufer.BEWERBUNGSZENTRALE + "#bildschirmzeit-ki", FIREFOX))
    }

    @Deprecated("Activity ohne AndroidX-Ergebnis-API, wie der Rest dieser App")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == ANRUFER_FRAGE) {
            if (Anrufer.erlaubt(this)) {
                anruferAn()
                return
            }
            if (permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(it) }) {
                Toast.makeText(this, R.string.anrufer_verweigert, Toast.LENGTH_LONG).show()
                oeffnen(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
            }
            anruferZeigen()
            return
        }
        if (requestCode == KONTAKTE_FRAGE) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                kontakteAn()
                return
            }
            if (!shouldShowRequestPermissionRationale(Manifest.permission.WRITE_CONTACTS)) {
                Toast.makeText(this, R.string.kontakte_verweigert, Toast.LENGTH_LONG).show()
                oeffnen(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
            }
            kontakteZeigen()
            return
        }
        if (requestCode != ANRUFE_FRAGE) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            anrufeAn()
            return
        }
        // Zweimal abgelehnt fragt Android nicht mehr: dann die App-Infos, dort unter Berechtigungen.
        if (!shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)) {
            Toast.makeText(this, R.string.anrufe_verweigert, Toast.LENGTH_LONG).show()
            oeffnen(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
        anrufeZeigen()
    }

    private fun loeschenFragen() {
        AlertDialog.Builder(this)
            .setTitle(R.string.loeschen_titel)
            .setMessage(R.string.loeschen_text)
            .setPositiveButton(R.string.loeschen_ja) { _, _ -> loeschen() }
            .setNegativeButton(R.string.abbrechen, null)
            .show()
    }

    /** Supabase löscht Anmeldung und Zahlen, der Verlauf ist leer; danach eine neue Kennung. Die Web-Apps trennen sich von selbst. */
    private fun loeschen() {
        faeden.execute {
            val geloescht = Rechner.allesLoeschen(applicationContext)
            imVordergrund {
                Toast.makeText(this, if (geloescht) R.string.geloescht else R.string.loeschen_ohne_netz, Toast.LENGTH_LONG).show()
                if (geloescht) {
                    zeitraum = Zeitraum.um(reiter, heute())
                    vomBalken = null
                    zurueckPflegen()
                }
                neuLaden()
            }
        }
    }

    private fun oeffnen(intent: Intent) = versuchen(listOf(intent))

    /** Der erste Versuch, den Android starten kann; sonst „Kein Browser gefunden“. */
    private fun versuchen(absichten: List<Intent>) {
        for (intent in absichten) {
            try {
                startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // nächster Versuch
            }
        }
        Toast.makeText(this, R.string.kein_browser, Toast.LENGTH_LONG).show()
    }

    private fun imVordergrund(arbeit: () -> Unit) {
        runOnUiThread { if (!isFinishing && !isDestroyed) arbeit() }
    }

    private companion object {
        const val ZUSTAND_REITER = "reiter"

        /** Die Schalter unter den Reitern, in der Reihenfolge von WidgetFilter. */
        private val ANSICHT = listOf(R.id.ansicht_alle to WidgetFilter.ALLE, R.id.ansicht_produktiv to WidgetFilter.PRODUKTIV, R.id.ansicht_unproduktiv to WidgetFilter.UNPRODUKTIV)
        const val ZUSTAND_BIS = "bis"
        const val ZUSTAND_VON = "von"
        const val ZUSTAND_AM = "gewaehltAm"
        const val ZUSTAND_UPDATE = "updateOben"
        const val ZUSTAND_BALKEN_REITER = "balkenReiter"
        const val ZUSTAND_BALKEN_BIS = "balkenBis"
        const val ZUSTAND_APP = "app"
        const val ZUSTAND_APP_NAME = "appName"
        const val ANRUFE_FRAGE = 41
        const val KONTAKTE_FRAGE = 42
        const val ANRUFER_FRAGE = 43
    }
}

/**
 * Der Verbinden-Link geht zuerst ausdrücklich an den Browser, in dem die
 * Web-App läuft (WebApp.browser: Chrome, die Bewerbungszentrale Firefox): Nur
 * dort landet die Kennung in ihrem localStorage. Im Standardbrowser (auf
 * Samsung oft Samsung Internet) landete sie im Speicher dieses Browsers, und
 * die Web-App blieb unverbunden. Gibt es den Browser nicht, dann doch der
 * Standardbrowser.
 */
fun verbindenAbsichten(link: String, browser: String = CHROME): List<Intent> {
    val uri = link.toUri()
    return listOf(Intent(Intent.ACTION_VIEW, uri).setPackage(browser), Intent(Intent.ACTION_VIEW, uri))
}

/** „Boxenstopp, Freizeit, Workout und Bewerbungen“ – alle Web-Apps (oder die eines Browsers) mit ihrem Namen im Widget. */
fun webAppsText(browser: String? = null): String {
    val namen = WebApp.entries.filter { browser == null || it.browser == browser }.map { it.anzeigename }
    return if (namen.size < 2) namen.joinToString() else namen.dropLast(1).joinToString(", ") + " und " + namen.last()
}

/** „Chrome ohne Boxenstopp, Freizeit und Workout, Firefox ohne Bewerbungen“ – oder nur für den einen Browser. */
fun browserOhneText(nur: String? = null): String =
    WebApp.entries.map { it.browser }.distinct().filter { nur == null || it == nur }
        .joinToString(", ") { "${browserName(it)} ohne ${webAppsText(it)}" }

/** „heute 23 Min., zuletzt 21:40“ oder „noch nicht verbunden“ – Schritt 2 der App. */
fun webStandText(web: WebDaten, app: String, jetzt: Long): String {
    val zuletzt = web.zuletzt[app]
    val text = if (zuletzt == null) {
        "noch nicht verbunden"
    } else {
        "heute ${dauerText(web.heute[app] ?: 0L)}, zuletzt ${zeitpunktText(zuletzt, jetzt)}"
    }
    return if (web.ohneNetz) "$text · ohne Netz" else text
}
/**
 * „Chrome heute 2 Std. 4 Min.: 1 Std. 30 Min. Seiten, 10 Min. ohne Namen,
 * 24 Min. nicht erfasst.“ – je Browser (ab einer Minute), Teile ab einer
 * Minute; null, wenn heute kein Browser lief. Tobi, 16.11.: „Zwei Stunden Chrome?“
 */
fun aufschluesselungText(zeiten: Map<String, BrowserZeit>): String? {
    val zeilen = ArrayList<String>()
    var nichtErfasst = false
    for ((name, pakete) in listOf("Firefox" to FIREFOXE, "Chrome" to CHROMES)) {
        val z = zeiten.filterKeys { it in pakete }.values.fold(BrowserZeit()) { a, b -> a + b }
        if (z.gesamt < 60) continue
        val teile = listOf(z.seiten to "Seiten", z.ohneName to "ohne Namen", z.keinWeb to "Web-Apps", z.nichtErfasst to "nicht erfasst")
            .filter { it.first >= 60 }.map { (s, was) -> "${dauerText(s)} $was" }
        if (z.nichtErfasst >= 60) nichtErfasst = true
        zeilen += "$name heute ${dauerText(z.gesamt)}: ${teile.joinToString(", ").ifEmpty { "alles unter einer Minute" }}."
    }
    if (zeilen.isEmpty()) return null
    if (nichtErfasst) zeilen += "„Nicht erfasst“: Die Bedienungshilfe lief da nicht oder hat den Browser nicht erkannt."
    return zeilen.joinToString("\n")
}
