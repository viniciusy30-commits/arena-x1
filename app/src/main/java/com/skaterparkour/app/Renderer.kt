package com.skaterparkour.app

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

class Renderer(val ctx: Context, val input: Input, val hud: HudState, val audio: Audio) : GLSurfaceView.Renderer {
    var game: Game? = null; private set
    @Volatile var paused = false
    @Volatile private var pendingAction: String? = null
    private var gP: GpuModel? = null; private var gE: GpuModel? = null
    private lateinit var boxP: Gl.Prog; private var boxVao = 0
    private lateinit var wallP: Gl.Prog; private var wallMesh = emptyList<Pair<Int, Int>>()
    private lateinit var skyP: Gl.Prog; private var skyVao = 0; private var skyN = 0; private var skyVao2 = 0; private var skyN2 = 0
    /** malha de uma caixa da pista, com o centro e o raio para não desenhar o que está longe */
    private class CityMesh(val box: Box, val vao: Int, val n: Int, val x: Float, val z: Float, val r: Float, val lvao: Int = 0, val ln: Int = 0) { var key = 0f }
    private var cityOrder = ArrayList<CityMesh>(); private var cityOrderSrc: List<CityMesh>? = null; private var sortN = 0
    private var city = emptyList<CityMesh>(); private var cityFor = -1; private var cityBuilt = -1
    private var neon: DiscoMesh? = null; private var neonFail = false
    private val rip = FloatArray(16)
    private var poolP: Gl.Prog? = null; private var waterP: Gl.Prog? = null; private var uwP: Gl.Prog? = null
    private var poolFail = false
    private class PoolGpu(val pool: Pool, val shell: Int, val shellN: Int, val water: Int, val waterN: Int)
    private var poolGpu = emptyList<PoolGpu>(); private var poolsFor = -1
    private var uwVao = 0
    /** piscinas retangulares (recortam o chão por retângulo) e a de água livre (recorta por textura de máscara) */
    private var rectPools = emptyList<Pool>(); private var maskPool: Pool? = null; private var maskTex = 0
    private val poolRect = FloatArray(48); private val rip8 = FloatArray(32)
    /** programas e malhas das piscinas, criados na primeira vez que o mapa tem água; se algo falhar, o jogo segue sem elas */
    private fun poolsReady(): Boolean {
        if (poolFail || Arena.pools.isEmpty()) return false
        try {
            if (poolP == null) { poolP = Gl.Prog(Shaders.POOL_VS, Shaders.POOL_FS); waterP = Gl.Prog(Shaders.WATER_VS, Shaders.WATER_FS); uwP = Gl.Prog(Shaders.UW_VS, Shaders.UW_FS)
                val v = IntArray(1); glGenVertexArrays(1, v, 0); uwVao = v[0] }
            if (poolsFor != Arena.pools.size) {
                poolGpu = Arena.pools.map { p -> val sh = PoolMesh.shell(p); val wt = PoolMesh.water(p)
                    PoolGpu(p, vao(sh, intArrayOf(3, 3, 3)), sh.size / PoolMesh.STRIDE, vao(wt, intArrayOf(3, 1)), wt.size / 4) }
                poolsFor = Arena.pools.size
                rectPools = Arena.pools.filter { it.mask == null }.take(12)
                if (maskTex != 0) { glDeleteTextures(1, intArrayOf(maskTex), 0); maskTex = 0 }
                maskPool = Arena.pools.firstOrNull { it.mask != null }
                maskPool?.mask?.let { m ->
                    val bb = ByteBuffer.allocateDirect(m.nx * m.nz).order(ByteOrder.nativeOrder())
                    for (k in 0 until m.nx * m.nz) bb.put(if (m.bits[k]) (-1).toByte() else 0.toByte())
                    bb.position(0)
                    val t = IntArray(1); glGenTextures(1, t, 0); maskTex = t[0]
                    glBindTexture(GL_TEXTURE_2D, maskTex); glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
                    glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, m.nx, m.nz, 0, GL_RED, GL_UNSIGNED_BYTE, bb)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
                }
            }
        } catch (e: Throwable) { poolFail = true; return false }
        return true
    }
    private lateinit var skinP: Gl.Prog; private lateinit var floorP: Gl.Prog; private lateinit var barP: Gl.Prog; private lateinit var fxP: Gl.Prog
    private var gridVao = 0; private var gridN = 0
    private var floorVao = 0; private var barVao = 0; private var barN = 0; private var fxVao = 0; private var fxBuf = 0
    private var fxData = ByteBuffer.allocateDirect(4096 * 8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val PM = FloatArray(16); private val VM = FloatArray(16); private val VP = FloatArray(16)
    private var w = 1; private var h = 1
    private var last = 0L
    @Volatile private var loaded = false
    /** skins do personagem: todas usam o mesmo esqueleto, então as animações servem para qualquer uma */
    private class Skin(val name: String, val md: ModelData)
    @Volatile private var skins: List<Skin> = emptyList()
    private var skinIdx = -1
    private fun applySkin(i: Int) {
        val l = skins; if (l.isEmpty()) return
        val k = ((i % l.size) + l.size) % l.size
        if (k == skinIdx && gP != null) return
        gP?.release(); gP = GpuModel(l[k].md); skinIdx = k
        hud.skinName = l[k].name
        ctx.getSharedPreferences("skin", 0).edit().putInt("idx", k).apply()
    }
    @Volatile private var data: Triple<ModelData, AnimSet, Pair<ModelData, AnimSet>>? = null
    private var gameJson = ""
    private var gaspJson = ""
    private var motion: ByteArray? = null
    private var barTrack: ByteArray? = null
    private var ledgeTrack: ByteArray? = null
    private var wallTrack: ByteArray? = null
    private var pkTrack: ByteArray? = null
    private var fxTrack: ByteArray? = null
    private var plTrack: ByteArray? = null
    private var glTrack: ByteArray? = null
    private var bfTrack: ByteArray? = null
    private var p4Track: ByteArray? = null
    private var paTrack: ByteArray? = null
    private var wcTrack: ByteArray? = null
    private var lcTrack: ByteArray? = null
    private var bmTrack: ByteArray? = null
    private var ldTrack: ByteArray? = null
    private var wnTrack: ByteArray? = null
    @Volatile var error: String? = null

    fun action(a: String) { pendingAction = a }

    override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
        skinP = Gl.Prog(Shaders.SKIN_VS, Shaders.SKIN_FS)
        floorP = Gl.Prog(Shaders.FLOOR_VS, Shaders.FLOOR_FS)
        barP = Gl.Prog(Shaders.BAR_VS, Shaders.BAR_FS)
        fxP = Gl.Prog(Shaders.FX_VS, Shaders.FX_FS)
        // caixas do parkour: cubo unitário com normais
        boxP = Gl.Prog(Shaders.BOX_VS, Shaders.BOX_FS)
        val cube = ArrayList<Float>()
        for (axis in 0 until 3) for (side in 0..1) {
            for ((u, v) in listOf(0 to 0, 1 to 0, 0 to 1, 0 to 1, 1 to 0, 1 to 1)) {
                val p = FloatArray(3); p[axis] = side.toFloat(); p[(axis + 1) % 3] = u.toFloat(); p[(axis + 2) % 3] = v.toFloat()
                p.forEach { cube.add(it) }
                for (k in 0 until 3) cube.add(if (k == axis) side * 2f - 1f else 0f)
            }
        }
        boxVao = vao(cube.toFloatArray(), intArrayOf(3, 3))
        wallP = Gl.Prog(Shaders.WALL_VS, Shaders.WALL_FS); wallMesh = emptyList(); city = emptyList()
        skyP = Gl.Prog(Shaders.SKY_VS, Shaders.SKY_FS)
        TechCity.skyline().let { skyVao = vao(it, intArrayOf(3, 3, 3)); skyN = it.size / TechWall.STRIDE }
        TechCity.skyline(false).let { skyVao2 = vao(it, intArrayOf(3, 3, 3)); skyN2 = it.size / TechWall.STRIDE }
        // chão
        run { val n = 40; val c = 3f; val v = ArrayList<Float>()
            for (i in -n until n) for (j in -n until n) { val x0 = i * c; val z0 = j * c; val x1 = x0 + c; val z1 = z0 + c
                for (p in listOf(x0 to z0, x1 to z0, x0 to z1, x1 to z0, x1 to z1, x0 to z1)) { v.add(p.first); v.add(0f); v.add(p.second) } }
            gridN = v.size / 3; gridVao = vao(v.toFloatArray(), intArrayOf(3)) }
        floorVao = vao(floatArrayOf(-260f, 0f, -260f, -260f, 0f, 260f, 260f, 0f, -260f, 260f, 0f, -260f, -260f, 0f, 260f, 260f, 0f, 260f), intArrayOf(3))
        // barras de som em anel
        val d = ArrayList<Float>(); val N = 96
        for (i in 0 until N) {
            val a = i / N.toFloat() * 6.2832f; val wd = 0.028f; val r = 16f; val c = if (i % 24 < 12) 0f else 1f
            fun q(da: Float, y: Float) { d.add(cos(a + da) * r); d.add(y); d.add(sin(a + da) * r); d.add(i.toFloat()); d.add(c); d.add(0f) }
            q(-wd, 0f); q(wd, 0f); q(-wd, 1f); q(-wd, 1f); q(wd, 0f); q(wd, 1f)
        }
        barN = d.size / 6; barVao = vao(d.toFloatArray(), intArrayOf(3, 3))
        val v = IntArray(1); glGenVertexArrays(1, v, 0); fxVao = v[0]; glBindVertexArray(fxVao)
        val b = IntArray(1); glGenBuffers(1, b, 0); fxBuf = b[0]; glBindBuffer(GL_ARRAY_BUFFER, fxBuf)
        glBufferData(GL_ARRAY_BUFFER, 4096 * 8 * 4, null, GL_DYNAMIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 32, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, 32, 12)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 1, GL_FLOAT, false, 32, 28)
        glBindVertexArray(0)
        // recarrega GPU (o contexto pode ter sido recriado)
        gP = null; gE = null
        if (data == null) startLoading()
    }

    /** buffer de cada malha criada por [vao], para poder apagar as malhas antigas quando o mapa é refeito */
    private val vaoBuf = HashMap<Int, Int>()
    private fun freeVao(id: Int) {
        if (id == 0) return
        glDeleteVertexArrays(1, intArrayOf(id), 0)
        vaoBuf.remove(id)?.let { glDeleteBuffers(1, intArrayOf(it), 0) }
    }
    private fun vao(a: FloatArray, layout: IntArray): Int {
        val v = IntArray(1); glGenVertexArrays(1, v, 0); glBindVertexArray(v[0])
        vaoBuf[v[0]] = Gl.buffer(GL_ARRAY_BUFFER, Gl.fb(a), a.size * 4)
        val stride = layout.sum() * 4; var off = 0
        layout.forEachIndexed { i, n -> glEnableVertexAttribArray(i); glVertexAttribPointer(i, n, GL_FLOAT, false, stride, off); off += n * 4 }
        glBindVertexArray(0); return v[0]
    }

    private fun startLoading() {
        Thread {
            try {
                val am = ctx.assets
                hud.loadMsg = "Carregando o Neon Drift…"
                val mp = ModelData(am.readAll("g/player.mdl")); val ap = AnimSet(am.readAll("g/player.anm"))
                hud.loadMsg = "Carregando as animações…"
                ap.merge(AnimSet(am.readAll("g/gasp.anm")))
                ap.merge(AnimSet(am.readAll("g/bar.anm")))
                barTrack = am.readAll("g/bar.trk")
                ap.merge(AnimSet(am.readAll("g/ledge.anm")))
                ledgeTrack = am.readAll("g/ledge.trk")
                ap.merge(AnimSet(am.readAll("g/wall.anm")))
                wallTrack = am.readAll("g/wall.trk")
                ap.merge(AnimSet(am.readAll("g/pk.anm")))
                pkTrack = am.readAll("g/pk.trk")
                ap.merge(AnimSet(am.readAll("g/fx.anm")))
                fxTrack = am.readAll("g/fx.trk")
                ap.merge(AnimSet(am.readAll("g/pl.anm")))
                plTrack = am.readAll("g/pl.trk")
                ap.merge(AnimSet(am.readAll("g/gl.anm")))
                glTrack = am.readAll("g/gl.trk")
                ap.merge(AnimSet(am.readAll("g/wn.anm")))
                wnTrack = am.readAll("g/wn.trk")
                ap.merge(AnimSet(am.readAll("g/bf.anm")))
                bfTrack = am.readAll("g/bf.trk")
                ap.merge(AnimSet(am.readAll("g/p4.anm")))
                p4Track = am.readAll("g/p4.trk")
                ap.merge(AnimSet(am.readAll("g/ld.anm")))
                ldTrack = am.readAll("g/ld.trk")
                ap.merge(AnimSet(am.readAll("g/wc.anm")))
                wcTrack = am.readAll("g/wc.trk")
                ap.merge(AnimSet(am.readAll("g/lc.anm")))
                lcTrack = am.readAll("g/lc.trk")
                ap.merge(AnimSet(am.readAll("g/bm.anm")))
                bmTrack = am.readAll("g/bm.trk")
                ap.merge(AnimSet(am.readAll("g/pa.anm")))
                paTrack = am.readAll("g/pa.trk")
                ap.merge(AnimSet(am.readAll("g/ps.anm")))
                gaspJson = String(am.readAll("g/gasp.json"), Charsets.UTF_8)
                motion = am.readAll("g/gasp.mm")
                hud.loadMsg = "Carregando o Cyan Sentinel…"
                val me = ModelData(am.readAll("g/enemy.mdl")); val ae = AnimSet(am.readAll("g/enemy.anm"))
                gameJson = String(am.readAll("g/gamedata.json"), Charsets.UTF_8)
                val sl = ArrayList<Skin>(); sl.add(Skin("Tidal Ink", mp))
                try { sl.add(Skin("Clássica", ModelData(am.readAll("g/player_classic.mdl")))) } catch (_: Throwable) {}
                skins = sl
                data = Triple(mp, ap, me to ae)
                hud.loadMsg = "Preparando a arena…"
            } catch (e: Throwable) { error = e.toString(); hud.loadMsg = "Erro ao carregar: " + e.message }
        }.start()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height; glViewport(0, 0, w, h); if (resIdx == 0) { baseW = width; baseH = height } }
    /** resolução dinâmica: se o quadro demora de forma contínua, a imagem é desenhada em menos pixels (só desce) */
    var onResize: ((Int, Int) -> Unit)? = null
    private var baseW = 0; private var baseH = 0; private var resIdx = 0; private var slowT = 0f; private var warm = 0
    private val resScale = floatArrayOf(1f, 0.86f, 0.74f, 0.64f)

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime(); var dt = if (last == 0L) 0.016f else (now - last) / 1e9f; last = now; dt = dt.coerceIn(0.001f, 0.05f)
        val d = data
        if (d != null && (gP == null || game == null)) {
            gP = null; skinIdx = -1; applySkin(ctx.getSharedPreferences("skin", 0).getInt("idx", 0)); gE = GpuModel(d.third.first)
            if (game == null) {
                val g = Game(audio, input, hud); g.load(gameJson); g.loadGasp(gaspJson); motion?.let { g.loadMotion(it) }; motion = null
                barTrack?.let { g.loadBar(it) }; barTrack = null
                ledgeTrack?.let { g.loadLedge(it) }; ledgeTrack = null
                wallTrack?.let { g.loadLedge(it) }; wallTrack = null
                pkTrack?.let { g.loadLedge(it) }; pkTrack = null
                fxTrack?.let { g.loadLedge(it) }; fxTrack = null
                plTrack?.let { g.loadLedge(it) }; plTrack = null
                glTrack?.let { g.loadLedge(it) }; glTrack = null
                wnTrack?.let { g.loadLedge(it) }; wnTrack = null
                bfTrack?.let { g.loadLedge(it) }; bfTrack = null
                p4Track?.let { g.loadLedge(it) }; p4Track = null
                paTrack?.let { g.loadLedge(it) }; paTrack = null
                ldTrack?.let { g.loadLedge(it) }; ldTrack = null
                wcTrack?.let { g.loadLedge(it) }; wcTrack = null
                lcTrack?.let { g.loadLedge(it) }; lcTrack = null
            bmTrack?.let { g.loadLedge(it) }; bmTrack = null
                g.init(Fighter(Skel(d.first, d.second), true), List(Game.MAX_E) { Fighter(Skel(d.third.first, d.third.second), false) })
                game = g; audio.start()
            }
            hud.loading = false
        }
        val g = game
        glClearColor(0.028f, 0.018f, 0.062f, 1f); glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        if (g == null) return
        pendingAction?.let { a -> pendingAction = null; if (a != "editor") g.stopEditor(); when (a) { "skin" -> applySkin(skinIdx + 1); "restart" -> g.reset(); "dance" -> g.startParty(); "fight" -> g.startFight(); "train" -> g.startTraining(false); "train2" -> g.startTraining(true); "viewer" -> g.startViewer(); "parkour" -> g.openParkour(false); "city" -> g.openParkour(true); "roofs" -> g.openMap(1); "editor" -> g.startEditor(ctx); "custom" -> g.openCustom(LevelStore.load(ctx)); "neon" -> g.openCustom(LLevel.fromJson(org.json.JSONObject(String(ctx.assets.readAll("g/neon_city.json"), Charsets.UTF_8)))); else -> if (a.startsWith("v:")) g.viewerCmd(a) } }
        frameDt += (dt - frameDt) * 0.05f
        if (!paused && baseW > 0 && resIdx < resScale.size - 1 && ++warm > 240) {
            if (frameDt > 0.0185f) slowT += dt else slowT = 0f
            if (slowT > 1.5f) {
                resIdx++; slowT = 0f; warm = 0; frameDt = 0.0167f
                onResize?.invoke((baseW * resScale[resIdx]).toInt(), (baseH * resScale[resIdx]).toInt())
            }
        }
        if (!paused) g.step(dt) else { g.P.f.pose(); for (e in g.active) e.f.pose() }
        draw(g)
    }

    private var frameDt = 0.016f
    private fun draw(g: Game) {
        val asp = w / h.toFloat()
        M.perspective(g.fov * PI.toFloat() / 180f, asp, 0.08f, 110f, PM)
        M.lookAt(g.cam[0], g.cam[1], g.cam[2], g.cam[3], g.cam[4], g.cam[5], VM); M.mul(PM, VM, VP)
        val bt = (g.t / Audio.BEAT) % 1f; val beat = (1f - bt).pow(3)
        glEnable(GL_DEPTH_TEST); glDisable(GL_BLEND); glDisable(GL_CULL_FACE); glDepthMask(true)
        if (cityFor != g.courseVer) {
            neon?.release(); neon = null; neonFail = false
            if (cityFor >= 0) {   // libera a GPU das malhas do mapa anterior
                for (m in city) { freeVao(m.vao); freeVao(m.lvao) }
                for (wm in wallMesh) freeVao(wm.first)
                for (pg in poolGpu) { freeVao(pg.shell); freeVao(pg.water) }
                cityOrder = ArrayList(); cityOrderSrc = null
            }
            cityFor = g.courseVer; city = emptyList(); wallMesh = emptyList(); poolsFor = -1; poolGpu = emptyList()
        }
        val street = g.mode == 3 && !g.viewer
        if (street) {   // céu e cidade ao fundo
            glClearColor(TechCity.ZENITH[0], TechCity.ZENITH[1], TechCity.ZENITH[2], 1f); glClear(GL_COLOR_BUFFER_BIT)
            glDisable(GL_DEPTH_TEST); glUseProgram(skyP.id); glUniformMatrix4fv(skyP.u("uVP"), 1, false, VP, 0)
            glUniform3f(skyP.u("uOff"), g.cam[0], 0f, g.cam[2]); if (g.course.map >= 1) { glBindVertexArray(skyVao2); glDrawArrays(GL_TRIANGLES, 0, skyN2) } else { glBindVertexArray(skyVao); glDrawArrays(GL_TRIANGLES, 0, skyN) }; glEnable(GL_DEPTH_TEST)
            val meshLvl = g.course.level?.mesh?.isNotEmpty() == true
            if (city.isEmpty() && cityBuilt != g.courseVer) { cityBuilt = g.courseVer; city = g.course.boxes.filter { TechCity.has(it) && !(meshLvl && it.tint != null) }.map { b ->
                val m = TechCity.build(b, g.course)
                CityMesh(b, vao(m, intArrayOf(3, 3, 3)), m.size / TechWall.STRIDE, (b.x0 + b.x1) / 2f, (b.z0 + b.z1) / 2f, hypot(b.x1 - b.x0, b.z1 - b.z0) / 2f + 1f)
            } }
        }
        // chão
        glUseProgram(floorP.id)
        glUniformMatrix4fv(floorP.u("uVP"), 1, false, VP, 0)
        glUniform3f(floorP.u("uEye"), g.cam[0], g.cam[1], g.cam[2]); glUniform2f(floorP.u("uA"), g.bodyX, g.bodyZ); glUniform2f(floorP.u("uB"), g.warnX, g.warnZ)
        val sh = FloatArray(16); var ns = 0
        for (e in g.active) { if (ns >= 8) break; sh[ns * 2] = e.f.x; sh[ns * 2 + 1] = e.f.z; ns++ }
        glUniform2fv(floorP.u("uS"), 8, sh, 0); glUniform1i(floorP.u("uN"), ns)
        glUniform2f(floorP.u("uRing"), g.warnPhase, 0f); glUniform1f(floorP.u("uWarn"), g.warn)
        glUniform1f(floorP.u("uBeat"), beat); glUniform1f(floorP.u("uBar"), floor(g.t / Audio.BEAT))
        val pk = g.mode == 3 && !g.viewer
        glUniform2f(floorP.u("uC"), if (pk) g.bodyX else 0f, if (pk) g.bodyZ else 0f); glUniform1f(floorP.u("uPk"), if (pk) 1f else 0f)
        for (i in 0 until 4) { val q = g.rips.getOrNull(i); rip[i * 4] = q?.x ?: 0f; rip[i * 4 + 1] = q?.z ?: 0f; rip[i * 4 + 2] = if (q != null) g.t - q.t0 else -1f; rip[i * 4 + 3] = q?.k ?: 0f }
        glUniform4fv(floorP.u("uRip"), 4, rip, 0)
        val pools = pk && poolsReady()
        val np = if (pools) rectPools.size else 0
        for (i in 0 until np) { val p = rectPools[i]; poolRect[i * 4] = p.x0; poolRect[i * 4 + 1] = p.x1; poolRect[i * 4 + 2] = p.z0; poolRect[i * 4 + 3] = p.z1 }
        glUniform1i(floorP.u("uNP"), np); if (np > 0) glUniform4fv(floorP.u("uPool"), np, poolRect, 0)
        val mk = if (pools) maskPool?.mask else null
        glUniform1i(floorP.u("uMask"), 5)
        if (mk != null && maskTex != 0) {
            glActiveTexture(GL_TEXTURE5); glBindTexture(GL_TEXTURE_2D, maskTex); glActiveTexture(GL_TEXTURE0)
            glUniform1f(floorP.u("uMaskOn"), 1f); glUniform4f(floorP.u("uMaskR"), mk.ox, mk.oz, mk.nx * mk.cell, mk.nz * mk.cell)
        } else glUniform1f(floorP.u("uMaskOn"), 0f)
        // morros: os mesmos do Arena.terrain; o chão da pista é uma malha que acompanha a câmera
        val hl = Arena.hills
        val nh = if (pk) min(8, hl.size) else 0
        glUniform1i(floorP.u("uNH"), nh)
        if (nh > 0) {
            val ha = FloatArray(32); val hb = FloatArray(32)
            for (i in 0 until nh) { val h = hl[i]; ha[i * 4] = h.x; ha[i * 4 + 1] = h.z; ha[i * 4 + 2] = h.rx; ha[i * 4 + 3] = h.rz; hb[i * 4] = h.h }
            glUniform4fv(floorP.u("uHA"), 8, ha, 0); glUniform4fv(floorP.u("uHB"), 8, hb, 0)
        }
        // o chão tem o shader mais pesado: desenhado depois das paredes, o teste de profundidade descarta o que elas cobrem
        var floorDone = false
        fun drawFloor() {
            if (floorDone) return
            floorDone = true
            glUseProgram(floorP.id)
            if (pk) {
                glUniform2f(floorP.u("uOff"), Math.round(g.cam[0] / 3f) * 3f, Math.round(g.cam[2] / 3f) * 3f)
                glBindVertexArray(gridVao); glDrawArrays(GL_TRIANGLES, 0, gridN)
            } else { glUniform2f(floorP.u("uOff"), 0f, 0f); glBindVertexArray(floorVao); glDrawArrays(GL_TRIANGLES, 0, 6) }
        }
        if (pools) {   // casca das piscinas (fundo, paredes, borda, boias)
            val pp = poolP!!
            glUseProgram(pp.id); glUniformMatrix4fv(pp.u("uVP"), 1, false, VP, 0)
            glUniform3f(pp.u("uEye"), g.cam[0], g.cam[1], g.cam[2]); glUniform2f(pp.u("uC"), g.bodyX, g.bodyZ)
            glUniform1f(pp.u("uT"), g.t); glUniform1f(pp.u("uBeat"), beat)
            for (pg in poolGpu) { val p = pg.pool
                glUniform4f(pp.u("uInfo"), p.x0, p.x1, p.z0, p.z1); glUniform1f(pp.u("uWl"), p.wl); glUniform1f(pp.u("uLane"), p.lanes.toFloat())
                glBindVertexArray(pg.shell); glDrawArrays(GL_TRIANGLES, 0, pg.shellN) }
        }
        // obstáculos (o vidro, transparente, por último)
        if (!g.viewer) {
            if (g.mode == 3) {
                if (wallMesh.isEmpty()) wallMesh = (g.course.walls.map { TechWall.build(it) } + g.course.panels.map { TechWall.build(it) })
                    .map { vao(it, intArrayOf(3, 3, 3)) to it.size / TechWall.STRIDE }
                glUseProgram(wallP.id); glUniformMatrix4fv(wallP.u("uVP"), 1, false, VP, 0); glUniform1f(wallP.u("uBeat"), beat)
                glUniform3f(wallP.u("uEye"), g.cam[0], g.cam[1], g.cam[2])
                for ((id, n) in wallMesh) { glBindVertexArray(id); glDrawArrays(GL_TRIANGLES, 0, n) }
                // corte: atrás da câmera, fora do campo de visão e longe demais (mais perto quando o quadro demora)
                val far = if (frameDt > 0.024f) 66f else if (frameDt > 0.019f) 78f else 90f
                val cx = g.cam[0]; val cz = g.cam[2]
                var fx = g.cam[3] - cx; var fz = g.cam[5] - cz
                val hl = hypot(fx, fz)
                val cull = hl > 0.5f && abs(g.cam[4] - g.cam[1]) < hl * 0.6f
                if (cull) { fx /= hl; fz /= hl }
                val tanH = tan(g.fov * PI.toFloat() / 360f) * asp * 1.2f
                // do mais perto para o mais longe: o que fica atrás de uma parede é descartado antes de rodar o shader caro
                if (cityOrderSrc !== city) { cityOrder = ArrayList(city); cityOrderSrc = city }
                if (++sortN % 6 == 0) {
                    for (m in cityOrder) { val ddx = m.x - cx; val ddz = m.z - cz; m.key = ddx * ddx + ddz * ddz }
                    cityOrder.sortBy { it.key }
                }
                for (m in cityOrder) {
                    if (!m.box.visible || m.box.ghost) continue
                    val dx = m.x - cx; val dz = m.z - cz
                    val dist = hypot(dx, dz) - m.r
                    if (dist > far) continue
                    if (cull && dist > 3f) {
                        val fw = dx * fx + dz * fz; val lat = abs(-dx * fz + dz * fx)
                        if (fw < -m.r - 1f || lat - m.r > max(fw, 0f) * tanH + 4f) continue
                    }
                    glBindVertexArray(m.vao); glDrawArrays(GL_TRIANGLES, 0, m.n)
                }
                val lm = g.course.level?.mesh
                if (!lm.isNullOrEmpty()) {
                    if (neon == null && !neonFail) try { neon = DiscoMesh(ctx.assets, lm) } catch (_: Throwable) { neonFail = true }
                    neon?.draw(VP, g.cam[0], g.cam[1], g.cam[2], beat)
                }
            }
            glUseProgram(boxP.id); glUniformMatrix4fv(boxP.u("uVP"), 1, false, VP, 0); glUniform1f(boxP.u("uBeat"), beat)
            glBindVertexArray(boxVao)
            val boxes = Arena.boxes
            for (pass in 0..1) {
                if (pass == 1) { drawFloor(); glEnable(GL_BLEND); glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA); glDepthMask(false) }
                for (b in boxes) {
                    if (!b.visible || b.style == 9 || (b.style == 5 || b.style == 20 || b.ghost) != (pass == 1)) continue
                    if (street && pass == 0 && !b.dyn) continue   // na pista os sólidos são as malhas detalhadas
                    glUniform3f(boxP.u("uMin"), b.x0, b.y0 + b.lift, b.z0); glUniform3f(boxP.u("uSize"), b.x1 - b.x0, b.h - b.y0, b.z1 - b.z0)
                    glUniform3f(boxP.u("uRot"), b.angle, b.pivY, b.pivZ); glUniform1i(boxP.u("uStyle"), if (b.ghost && b.style != 5 && b.style < 22) 8 else b.style)
                    glDrawArrays(GL_TRIANGLES, 0, 36)
                }
            }
            glDisable(GL_BLEND); glDepthMask(true)
        }
        drawFloor()
        // lutadores
        glUseProgram(skinP.id)
        glUniformMatrix4fv(skinP.u("uVP"), 1, false, VP, 0)
        glUniform3f(skinP.u("uEye"), g.cam[0], g.cam[1], g.cam[2])
        glUniform1i(skinP.u("uT"), 0); glUniform1i(skinP.u("uJ"), 1); glUniform1f(skinP.u("uBeat"), beat)
        for (a in g.drawList()) { val gm = if (a.isPlayer) gP!! else gE!!
            glActiveTexture(GL_TEXTURE1); gm.uploadJoints(a.f.skel.jointMats)
            glUniformMatrix4fv(skinP.u("uM"), 1, false, a.f.model, 0)
            val robot = !a.isPlayer
            glUniform1f(skinP.u("uRobot"), if (robot) 1f else 0f); glUniform1f(skinP.u("uFlash"), a.f.flash)
            val tele = robot && a.teleK > 0f
            glUniform3f(skinP.u("uGlow"), a.glow[0], a.glow[1], a.glow[2])
            glUniform2f(skinP.u("uHolo"), if (a.isPlayer && g.holoP >= 0f && g.mode == 3) g.holoP else -1f, a.f.y)
            glUniform1f(skinP.u("uPower"), if (a.st == St.DOWN) 0.05f else if (tele) 1.25f + a.teleK * 0.9f else 1f)
            glActiveTexture(GL_TEXTURE0)
            for (p in gm.prims) { glBindTexture(GL_TEXTURE_2D, p.tex); glBindVertexArray(p.vao); glDrawElements(GL_TRIANGLES, p.count, GL_UNSIGNED_INT, 0) }
        }
        if (pools) {   // superfície da água, com transparência
            val wp = waterP!!
            glEnable(GL_BLEND); glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA); glDepthMask(false)
            glUseProgram(wp.id); glUniformMatrix4fv(wp.u("uVP"), 1, false, VP, 0)
            glUniform3f(wp.u("uEye"), g.cam[0], g.cam[1], g.cam[2]); glUniform2f(wp.u("uC"), g.bodyX, g.bodyZ)
            glUniform1f(wp.u("uT"), g.t); glUniform1f(wp.u("uBeat"), beat)
            glUniform1f(wp.u("uNeon"), if (g.mode == 3 && g.course.map >= 1) 1f else 0f)
            for (i in 0 until 8) { val q = g.wrips.getOrNull(i); rip8[i * 4] = q?.x ?: 0f; rip8[i * 4 + 1] = q?.z ?: 0f; rip8[i * 4 + 2] = if (q != null) g.t - q.t0 else -1f; rip8[i * 4 + 3] = q?.k ?: 0f }
            glUniform4fv(wp.u("uRip"), 8, rip8, 0)
            for (pg in poolGpu) { val p = pg.pool
                glUniform4f(wp.u("uInfo"), p.x0, p.x1, p.z0, p.z1); glUniform1f(wp.u("uWl"), p.wl)
                glBindVertexArray(pg.water); glDrawArrays(GL_TRIANGLES, 0, pg.waterN) }
            // câmera embaixo d'água: véu azul na tela toda
            val ex = g.cam[0]; val ey = g.cam[1]; val ez = g.cam[2]
            poolGpu.firstOrNull { ey < it.pool.wl && it.pool.has(ex, ez) }?.let { pg ->
                val up = uwP!!; glUseProgram(up.id); glUniform1f(up.u("uT"), g.t); glUniform1f(up.u("uDepth"), pg.pool.wl - ey)
                glDisable(GL_DEPTH_TEST); glBindVertexArray(uwVao); glDrawArrays(GL_TRIANGLES, 0, 3); glEnable(GL_DEPTH_TEST) }
            glDisable(GL_BLEND); glDepthMask(true)
        }
        // barras + partículas (aditivo)
        glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE); glDepthMask(false)
        glUseProgram(barP.id); glUniformMatrix4fv(barP.u("uVP"), 1, false, VP, 0); glUniform1f(barP.u("uT"), g.t); glUniform1f(barP.u("uBeat"), beat)
        if (g.mode != 3 || g.viewer) { glBindVertexArray(barVao); glDrawArrays(GL_TRIANGLES, 0, barN) }
        val n = min(g.parts.size, 4096)
        if (n > 0) {
            fxData.position(0)
            for (i in 0 until n) { val q = g.parts[i]; fxData.put(q.x); fxData.put(q.y); fxData.put(q.z); fxData.put(q.r); fxData.put(q.g); fxData.put(q.b); fxData.put(min(1f, q.life / q.max * 1.6f)); fxData.put(q.s) }
            fxData.position(0)
            glUseProgram(fxP.id); glUniformMatrix4fv(fxP.u("uVP"), 1, false, VP, 0); glUniform1f(fxP.u("uH"), h * 1.25f)
            glBindVertexArray(fxVao); glBindBuffer(GL_ARRAY_BUFFER, fxBuf); glBufferSubData(GL_ARRAY_BUFFER, 0, n * 32, fxData)
            glDisable(GL_DEPTH_TEST); glDrawArrays(GL_POINTS, 0, n)
        }
        glDepthMask(true); glBindVertexArray(0)
    }
}
