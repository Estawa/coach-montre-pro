package fr.guilhem.coachmontre

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import java.io.File

/** Cartes OpenStreetMap (osmdroid) pour afficher les parcours. */
object Carte {
    private var pret = false

    fun preparer(ctx: Context) {
        if (pret) return
        val c = Configuration.getInstance()
        c.load(ctx, ctx.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        c.userAgentValue = "fr.guilhem.coachmontre (Coach Montre Pro)"
        val base = File(ctx.filesDir, "osmdroid")
        c.osmdroidBasePath = base
        c.osmdroidTileCache = File(base, "tuiles")
        pret = true
    }

    @SuppressLint("ClickableViewAccessibility")
    fun creer(ctx: Context, dansDefilement: Boolean): MapView {
        preparer(ctx)
        val m = MapView(ctx)
        m.setTileSource(TileSourceFactory.MAPNIK)
        m.setMultiTouchControls(true)
        m.zoomController.setVisibility(CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT)
        m.isTilesScaledToDpi = true
        m.minZoomLevel = 3.0
        m.maxZoomLevel = 19.0
        if (dansDefilement) {
            // La carte garde le doigt : la page ne défile pas quand on déplace la carte
            m.setOnTouchListener { v, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> v.parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
        return m
    }

    fun points(t: Trace): List<GeoPoint> = (0 until t.taille).map { GeoPoint(t.lat[it], t.lon[it]) }

    fun ligne(m: MapView, t: Trace, couleur: Int, epaisseur: Float): Polyline {
        val p = Polyline(m)
        p.setPoints(points(t))
        p.outlinePaint.color = couleur
        p.outlinePaint.strokeWidth = epaisseur
        p.outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
        p.outlinePaint.strokeJoin = android.graphics.Paint.Join.ROUND
        m.overlays.add(p)
        return p
    }

    /** Cadre la carte sur tous les points, une fois la vue mesurée. */
    fun cadrer(m: MapView, pts: List<GeoPoint>) {
        if (pts.isEmpty()) return
        m.addOnFirstLayoutListener { _, _, _, _, _ ->
            try {
                if (pts.size == 1) { m.controller.setZoom(15.0); m.controller.setCenter(pts[0]) }
                else m.zoomToBoundingBox(BoundingBox.fromGeoPointsSafe(pts).increaseByScale(1.15f), false)
            } catch (e: Exception) { m.controller.setZoom(14.0); m.controller.setCenter(pts[0]) }
        }
    }
}
