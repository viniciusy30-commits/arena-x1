package com.skaterparkour.app

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Cenário feito por código (pista de dança, palco, piscina, torres, pontes, prédios ao fundo).
 * Arquivo "DMSH" v2 (little-endian): versão, nº de lotes; por lote: nome da textura (str; começa com "+" = soma luz, p.ex. feixes e água),
 * brilho (float), nº de vértices, nº de índices, vértices (x y z, nx ny nz, u v, r g b da luz já calculada = 11 floats) e índices (int32).
 * As texturas ficam em assets/g/t_<nome>.png. É só desenho: a colisão vem das caixas do nível.
 */
class DiscoMesh(am: AssetManager, path: String) {
    private class Batch(val vao: Int, val vbo: Int, val ebo: Int, val tex: Int, val n: Int, val glow: Float, val add: Boolean, val anim: Int)

    private val batches = ArrayList<Batch>()
    private val prog = Gl.Prog(VS, FS)
    private val t0 = System.nanoTime()

    init {
        val bin = Bin(am.readAll(path))
        bin.magic("DMSH")
        bin.i()
        val nb = bin.i()
        for (k in 0 until nb) {
            var name = bin.str()
            val add = name.startsWith("+")
            if (add) name = name.substring(1)
            val glow = bin.f()
            val nv = bin.i(); val ni = bin.i()
            val vf = bin.floats(nv * 11)
            val ib = bin.ints(ni)
            val vao = IntArray(1); glGenVertexArrays(1, vao, 0); glBindVertexArray(vao[0])
            val vbo = Gl.buffer(GL_ARRAY_BUFFER, Gl.fb(vf), vf.size * 4)
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 44, 0)
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 3, GL_FLOAT, false, 44, 12)
            glEnableVertexAttribArray(2); glVertexAttribPointer(2, 2, GL_FLOAT, false, 44, 24)
            glEnableVertexAttribArray(3); glVertexAttribPointer(3, 3, GL_FLOAT, false, 44, 32)
            val ibuf = ByteBuffer.allocateDirect(ni * 4).order(ByteOrder.nativeOrder())
            ibuf.asIntBuffer().put(ib); ibuf.position(0)
            val ebo = Gl.buffer(GL_ELEMENT_ARRAY_BUFFER, ibuf, ni * 4)
            glBindVertexArray(0)
            val anim = if (add && name.startsWith("beam")) 2 else if (name == "led_floor") 1 else if (name.startsWith("screen") || name.startsWith("holo")) 3 else 0
            batches.add(Batch(vao[0], vbo, ebo, loadTex(am, "g/t_$name.png"), ni, glow, add, anim))
        }
    }

    private fun loadTex(am: AssetManager, path: String): Int {
        val t = IntArray(1); glGenTextures(1, t, 0)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, t[0])
        val bmp = am.open(path).use { BitmapFactory.decodeStream(it) }
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
        return t[0]
    }

    fun draw(vp: FloatArray, ex: Float, ey: Float, ez: Float, beat: Float) {
        glUseProgram(prog.id)
        glUniformMatrix4fv(prog.u("uVP"), 1, false, vp, 0)
        glUniform3f(prog.u("uEye"), ex, ey, ez)
        glUniform1f(prog.u("uBeat"), beat)
        glUniform1f(prog.u("uTime"), ((System.nanoTime() - t0) / 1e9).toFloat() % 600f)
        glUniform1i(prog.u("uTex"), 0)
        glActiveTexture(GL_TEXTURE0)
        var blend = false
        for (b in batches) {
            if (b.add && !blend) { glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE); glDepthMask(false); blend = true }
            glBindTexture(GL_TEXTURE_2D, b.tex)
            glUniform1f(prog.u("uGlow"), b.glow)
            glUniform1f(prog.u("uAdd"), if (b.add) 1f else 0f)
            glUniform1i(prog.u("uAnim"), b.anim)
            glBindVertexArray(b.vao)
            glDrawElements(GL_TRIANGLES, b.n, GL_UNSIGNED_INT, 0)
        }
        if (blend) { glDisable(GL_BLEND); glDepthMask(true) }
        glBindVertexArray(0)
    }

    fun release() {
        for (b in batches) {
            glDeleteVertexArrays(1, intArrayOf(b.vao), 0)
            glDeleteBuffers(2, intArrayOf(b.vbo, b.ebo), 0)
            glDeleteTextures(1, intArrayOf(b.tex), 0)
        }
        batches.clear()
    }

    companion object {
        const val VS = """layout(location=0)in vec3 P;layout(location=1)in vec3 N;layout(location=2)in vec2 T;layout(location=3)in vec3 K;uniform mat4 uVP;uniform float uTime;uniform int uAnim;out vec3 w,n,k;out vec2 t;
void main(){vec3 p=P;
 if(uAnim==2){float a=uTime*.8+P.x*.35+P.z*.2;p+=T.y*vec3(sin(a),0.,cos(a*.8))*2.6;}
 w=p;n=N;t=T;k=K;gl_Position=uVP*vec4(p,1.);}"""
        const val FS = """in vec3 w,n,k;in vec2 t;uniform sampler2D uTex;uniform vec3 uEye;uniform float uBeat,uGlow,uAdd,uTime;uniform int uAnim;out vec4 o;
void main(){
 vec3 c=texture(uTex,t).rgb;
 float dist=length(uEye-w);
 float fog=smoothstep(90.,300.,dist)*.7;
 vec3 fc=vec3(.14,.09,.28);
 if(uAdd>.5){
  float pu=.30+.30*(.5+.5*sin(uTime*1.7+w.x*.4+w.z*.3));
  vec3 tint=vec3(.8+.2*sin(uTime*.9+w.x*.2),.8+.2*sin(uTime*1.1+1.),.8+.2*sin(uTime*.7+2.));
  o=vec4(c*tint*pu*(.8+.3*uBeat)*(1.-fog),1.);return;}
 if(uAnim==1){
  vec2 g=floor(t*10.);
  float wv=.5+.5*sin(uTime*1.8+(g.x+g.y)*.8);
  float rg=.5+.5*sin(length(t-.5)*16.-uTime*2.6);
  vec3 cc=mix(c,c.bgr,.5+.5*sin(uTime*.9+g.x*.9-g.y*.6));
  float b=.32+.30*wv*rg+.10*uBeat;
  o=vec4(mix(cc*b,fc,fog),1.);return;}
 vec3 nn=normalize(n);
 vec3 l=normalize(vec3(.35,.72,-.6));
 float sun=max(dot(nn,l),0.);
 float mx=max(c.r,max(c.g,c.b)),mn=min(c.r,min(c.g,c.b));
 float sat=(mx-mn)/max(mx,.001);
 float gl=smoothstep(.5,.85,mx)*smoothstep(.25,.6,sat)*uGlow;
 vec3 lit=c*(k*1.15+.18*sun);
 vec3 col=mix(lit,c*1.2,gl);
 if(uAnim==3) col*=.85+.25*sin(uTime*2.2+t.y*9.+w.x*.3);
 col*=1.+.15*uBeat*gl;
 col=mix(col,fc,fog);
 o=vec4(col,1.);}"""
    }
}
