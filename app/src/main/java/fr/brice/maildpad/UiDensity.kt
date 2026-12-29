package fr.brice.maildpad

import android.content.Context
import android.content.res.Configuration
import kotlin.math.roundToInt

/**
 * Densité d'interface stable, indépendante du DPI Override système.
 *
 * Même principe que S60 Launcher v1.7.45 : l'interface vise environ
 * [TARGET_WIDTH_DP] dp de large. Sans bornage, un override à 120 dpi sur
 * un écran 540 px donne 720 dp de large (tout minuscule) et le retour à
 * 240 dpi donne 360 dp (blocs fixes qui débordent, interface inutilisable).
 * Ici la densité effective est recalculée depuis la largeur réelle en
 * pixels : même rendu physique à 120, 240 ou toute valeur intermédiaire
 * (540 px → 180 dpi effectifs, soit 480 × 853 dp).
 * Bornes [MIN_DPI]..[MAX_DPI] pour les écrans très petits ou très grands.
 * Locale et fontScale utilisateur sont conservés (copie de la
 * configuration d'origine, seul densityDpi change ; scaledDensity suit).
 * Appliqué dans attachBaseContext de l'unique activité : tous les écrans
 * (liste, lecture, composition, réglages) et les dialogues AlertDialog
 * construits depuis l'activité héritent de la densité bornée.
 */
object UiDensity {
    private const val TARGET_WIDTH_DP = 480
    private const val MIN_DPI = 120
    private const val MAX_DPI = 320

    /** Densité effective pour une largeur d'écran en pixels. */
    fun effectiveDpi(widthPx: Int): Int {
        if (widthPx <= 0) return 160
        val dpi = (widthPx * 160f / TARGET_WIDTH_DP).roundToInt()
        return dpi.coerceIn(MIN_DPI, MAX_DPI)
    }

    /** Contexte à densité bornée, locale et fontScale inchangés. */
    fun wrap(base: Context): Context {
        val metrics = base.resources.displayMetrics
        val dpi = effectiveDpi(metrics.widthPixels)
        if (dpi == base.resources.configuration.densityDpi) return base
        val config = Configuration(base.resources.configuration)
        config.densityDpi = dpi
        val density = dpi / 160f
        config.screenWidthDp = (metrics.widthPixels / density).roundToInt()
        config.screenHeightDp = (metrics.heightPixels / density).roundToInt()
        config.smallestScreenWidthDp =
            minOf(config.screenWidthDp, config.screenHeightDp)
        return base.createConfigurationContext(config)
    }
}
