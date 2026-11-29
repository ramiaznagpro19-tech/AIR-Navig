package app.airnavig;

import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Convertit une vidéo MP4 (H.264/HEVC) en WebM (VP8 + Opus).
 *
 * Pourquoi : sur Android, le moteur décode le H.264 avec le décodeur matériel du téléphone,
 * et ces images ne peuvent pas être recopiées sur un canvas (bug Mozilla 1526207) : un éditeur
 * vidéo en page web affiche alors une image noire. Le VP8 est décodé par le moteur lui-même,
 * et s'affiche normalement sur un canvas.
 */
final class Transcoder {
    private static final String TAG = "AIRNavig";
    private static final long TIMEOUT = 10_000;

    interface Progress {
        void on(int percent);
    }

    /** Vidéo à convertir ? (piste H.264, HEVC, MPEG-4… mais pas déjà VP8/VP9/AV1) */
    static boolean needed(File in) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(in.getAbsolutePath());
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/"))
                    return !(m.contains("vp8") || m.contains("vp9") || m.contains("av01") || m.contains("av1"));
            }
        } catch (Exception ignored) {
        } finally {
            ex.release();
        }
        return false;
    }

    private static final class Sample {
        long off;
        int size, flags;
        long pts;
    }

    /** Échantillons encodés gardés sur disque (une vidéo de plusieurs minutes ne tient pas en mémoire). */
    private static final class Store {
        final File file;
        final FileOutputStream os;
        final List<Sample> list = new ArrayList<>();
        long pos;
        MediaFormat format;
        byte[] tmp = new byte[0];

        Store(File f) throws Exception {
            file = f;
            os = new FileOutputStream(f);
        }

        void add(ByteBuffer b, MediaCodec.BufferInfo info) throws Exception {
            if (info.size <= 0) return;
            if (tmp.length < info.size) tmp = new byte[info.size];
            b.position(info.offset);
            b.get(tmp, 0, info.size);
            os.write(tmp, 0, info.size);
            Sample s = new Sample();
            s.off = pos;
            s.size = info.size;
            s.pts = info.presentationTimeUs;
            s.flags = info.flags & ~MediaCodec.BUFFER_FLAG_CODEC_CONFIG;
            list.add(s);
            pos += info.size;
        }
    }

    static boolean run(File in, File out, Progress progress) {
        File dir = out.getParentFile();
        Store video = null, audio = null;
        try {
            video = new Store(new File(dir, ".video.bin"));
            long dur = encodeVideo(in, video, progress);
            video.os.close();
            if (video.list.isEmpty() || video.format == null) return false;
            try {
                audio = new Store(new File(dir, ".audio.bin"));
                encodeAudio(in, audio);
                audio.os.close();
                if (audio.list.isEmpty() || audio.format == null) audio = null;
            } catch (Throwable e) {
                Log.w(TAG, "conversion : son ignoré " + e);
                audio = null;
            }
            mux(out, video, audio);
            Log.i(TAG, "conversion : " + out.getName() + " " + out.length() + " octets, " + dur / 1000 + " ms");
            return out.length() > 0;
        } catch (Throwable e) {
            Log.w(TAG, "conversion impossible", e);
            return false;
        } finally {
            if (video != null) video.file.delete();
            if (audio != null) audio.file.delete();
            new File(dir, ".audio.bin").delete();
        }
    }

    private static void mux(File out, Store video, Store audio) throws Exception {
        MediaMuxer mx = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM);
        int vt = mx.addTrack(video.format);
        int at = audio != null ? mx.addTrack(audio.format) : -1;
        mx.start();
        try (RandomAccessFile vr = new RandomAccessFile(video.file, "r");
             RandomAccessFile ar = audio != null ? new RandomAccessFile(audio.file, "r") : null) {
            int vi = 0, ai = 0;
            byte[] buf = new byte[1 << 20];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (vi < video.list.size() || (audio != null && ai < audio.list.size())) {
                boolean takeVideo = audio == null || ai >= audio.list.size()
                        || (vi < video.list.size() && video.list.get(vi).pts <= audio.list.get(ai).pts);
                Sample s = takeVideo ? video.list.get(vi++) : audio.list.get(ai++);
                RandomAccessFile r = takeVideo ? vr : ar;
                if (buf.length < s.size) buf = new byte[s.size];
                r.seek(s.off);
                r.readFully(buf, 0, s.size);
                info.set(0, s.size, s.pts, s.flags);
                mx.writeSampleData(takeVideo ? vt : at, ByteBuffer.wrap(buf, 0, s.size), info);
            }
        } finally {
            mx.stop();
            mx.release();
        }
    }

    /* ============================== Image ============================== */

    private static long encodeVideo(File in, Store store, Progress progress) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(in.getAbsolutePath());
        int track = -1;
        MediaFormat inFmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("video/")) {
                track = i;
                inFmt = f;
                break;
            }
        }
        if (track < 0) throw new IllegalStateException("pas de piste vidéo");
        ex.selectTrack(track);
        int w = inFmt.getInteger(MediaFormat.KEY_WIDTH), h = inFmt.getInteger(MediaFormat.KEY_HEIGHT);
        int rot = inFmt.containsKey(MediaFormat.KEY_ROTATION) ? inFmt.getInteger(MediaFormat.KEY_ROTATION) : 0;
        long dur = inFmt.containsKey(MediaFormat.KEY_DURATION) ? inFmt.getLong(MediaFormat.KEY_DURATION) : 0;
        int fps = 30;
        try {
            if (inFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) fps = Math.max(1, Math.min(60, inFmt.getInteger(MediaFormat.KEY_FRAME_RATE)));
        } catch (Exception ignored) {
        }
        int ow = (rot % 180 == 0) ? w : h, oh = (rot % 180 == 0) ? h : w;
        int max = Math.max(ow, oh);
        if (max > 1920) {
            ow = ow * 1920 / max;
            oh = oh * 1920 / max;
        }
        ow &= ~1;
        oh &= ~1;

        String vp8 = MediaFormat.MIMETYPE_VIDEO_VP8;
        MediaFormat ef = MediaFormat.createVideoFormat(vp8, ow, oh);
        ef.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        ef.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_000_000, Math.min(16_000_000, (int) (ow * (long) oh * fps / 6))));
        ef.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        String encName = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(ef);
        MediaCodec enc = encName != null ? MediaCodec.createByCodecName(encName) : MediaCodec.createEncoderByType(vp8);
        enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        Gl gl = new Gl(enc.createInputSurface(), rot);
        enc.start();

        MediaCodec dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME));
        dec.configure(inFmt, gl.decoderSurface, null, 0);
        dec.start();

        MediaCodec.BufferInfo di = new MediaCodec.BufferInfo(), ei = new MediaCodec.BufferInfo();
        boolean inDone = false, decDone = false, encDone = false;
        int lastPct = -1;
        try {
            while (!encDone) {
                if (!inDone) {
                    int ib = dec.dequeueInputBuffer(TIMEOUT);
                    if (ib >= 0) {
                        ByteBuffer b = dec.getInputBuffer(ib);
                        int n = ex.readSampleData(b, 0);
                        if (n < 0) {
                            dec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            dec.queueInputBuffer(ib, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                if (!decDone) {
                    int ob = dec.dequeueOutputBuffer(di, TIMEOUT);
                    if (ob >= 0) {
                        boolean eos = (di.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        boolean render = di.size > 0;
                        dec.releaseOutputBuffer(ob, render);
                        if (render) {
                            gl.awaitFrame();
                            gl.draw(di.presentationTimeUs * 1000);
                            if (dur > 0 && progress != null) {
                                int pct = (int) Math.min(99, di.presentationTimeUs * 100 / dur);
                                if (pct / 5 != lastPct / 5) progress.on(pct);
                                lastPct = pct;
                            }
                        }
                        if (eos) {
                            enc.signalEndOfInputStream();
                            decDone = true;
                        }
                    }
                }
                int eb;
                while ((eb = enc.dequeueOutputBuffer(ei, decDone ? TIMEOUT : 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (eb == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        store.format = enc.getOutputFormat();
                    } else if (eb >= 0) {
                        if ((ei.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) store.add(enc.getOutputBuffer(eb), ei);
                        enc.releaseOutputBuffer(eb, false);
                        if ((ei.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encDone = true;
                            break;
                        }
                    }
                    if (!decDone) break;
                }
            }
        } finally {
            try { dec.stop(); } catch (Exception ignored) { }
            dec.release();
            try { enc.stop(); } catch (Exception ignored) { }
            enc.release();
            gl.release();
            ex.release();
        }
        return dur;
    }

    /** Copie l'image décodée vers l'encodeur, en la tournant selon l'orientation de la vidéo. */
    private static final class Gl {
        final Surface decoderSurface;
        private final SurfaceTexture st;
        private final HandlerThread thread = new HandlerThread("air-conversion");
        private final Object lock = new Object();
        private boolean frame;
        private EGLDisplay dpy;
        private EGLContext ctx;
        private EGLSurface surf;
        private final Surface encSurface;
        private int prog, tex, aPos, aTex, uTex;
        private final FloatBuffer quad;
        private final float[] stm = new float[16];

        Gl(Surface encoderInput, int rotation) {
            encSurface = encoderInput;
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] v = new int[2];
            EGL14.eglInitialize(dpy, v, 0, v, 1);
            int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142 /* EGL_RECORDABLE_ANDROID */, 1, EGL14.EGL_NONE};
            EGLConfig[] cfg = new EGLConfig[1];
            int[] n = new int[1];
            EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0);
            ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surf = EGL14.eglCreateWindowSurface(dpy, cfg[0], encoderInput, new int[]{EGL14.EGL_NONE}, 0);
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx);

            prog = program(
                    "attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uTex; varying vec2 vTex;"
                            + "void main(){ gl_Position = aPos; vTex = (uTex * aTex).xy; }",
                    "#extension GL_OES_EGL_image_external : require\n precision mediump float;"
                            + "varying vec2 vTex; uniform samplerExternalOES s; void main(){ gl_FragColor = texture2D(s, vTex); }");
            aPos = GLES20.glGetAttribLocation(prog, "aPos");
            aTex = GLES20.glGetAttribLocation(prog, "aTex");
            uTex = GLES20.glGetUniformLocation(prog, "uTex");
            int[] t = new int[1];
            GLES20.glGenTextures(1, t, 0);
            tex = t[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            // Coins de l'écran (x, y) et coordonnées de texture (s, t), tournés selon la vidéo.
            float[][] pos = {{-1, -1}, {1, -1}, {-1, 1}, {1, 1}};
            float[][] uv = {{0, 0}, {1, 0}, {0, 1}, {1, 1}};
            double a = Math.toRadians(-rotation);  // rotation horaire de l'image
            float c = (float) Math.round(Math.cos(a)), s = (float) Math.round(Math.sin(a));
            float[] q = new float[16];
            for (int i = 0; i < 4; i++) {
                float x = pos[i][0], y = pos[i][1];
                q[i * 4] = x * c - y * s;
                q[i * 4 + 1] = x * s + y * c;
                q[i * 4 + 2] = uv[i][0];
                q[i * 4 + 3] = uv[i][1];
            }
            quad = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            quad.put(q).position(0);

            thread.start();
            st = new SurfaceTexture(tex);
            st.setOnFrameAvailableListener(x -> {
                synchronized (lock) {
                    frame = true;
                    lock.notifyAll();
                }
            }, new Handler(thread.getLooper()));
            decoderSurface = new Surface(st);
        }

        void awaitFrame() throws InterruptedException {
            synchronized (lock) {
                long end = System.currentTimeMillis() + 2500;
                while (!frame) {
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) throw new IllegalStateException("image non reçue");
                    lock.wait(left);
                }
                frame = false;
            }
            st.updateTexImage();
        }

        void draw(long ptsNs) {
            st.getTransformMatrix(stm);
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(prog);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
            GLES20.glUniformMatrix4fv(uTex, 1, false, stm, 0);
            quad.position(0);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aPos);
            quad.position(2);
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aTex);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            EGLExt.eglPresentationTimeANDROID(dpy, surf, ptsNs);
            EGL14.eglSwapBuffers(dpy, surf);
        }

        void release() {
            try {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                EGL14.eglDestroySurface(dpy, surf);
                EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            } catch (Exception ignored) {
            }
            decoderSurface.release();
            st.release();
            encSurface.release();
            thread.quitSafely();
        }

        private static int program(String vs, String fs) {
            int p = GLES20.glCreateProgram();
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs));
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs));
            GLES20.glLinkProgram(p);
            return p;
        }

        private static int shader(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }
    }

    /* =============================== Son =============================== */

    private static void encodeAudio(File in, Store store) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 29) return;  // pas d'encodeur Opus avant Android 10
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(in.getAbsolutePath());
        int track = -1;
        MediaFormat inFmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) {
                track = i;
                inFmt = f;
                break;
            }
        }
        if (track < 0) {
            ex.release();
            return;
        }
        ex.selectTrack(track);
        int inRate = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int inCh = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int outCh = Math.min(2, inCh);
        final int outRate = 48000;

        MediaCodec dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME));
        dec.configure(inFmt, null, null, 0);
        dec.start();
        MediaFormat ef = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, outRate, outCh);
        ef.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
        MediaCodec enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
        enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        enc.start();

        MediaCodec.BufferInfo di = new MediaCodec.BufferInfo(), ei = new MediaCodec.BufferInfo();
        boolean inDone = false, decDone = false, encDone = false;
        short[] pending = new short[0];   // échantillons 48 kHz entrelacés pas encore envoyés
        int pendingLen = 0;
        long outFrames = 0;               // trames déjà envoyées à l'encodeur
        double srcPos = 0;                // position de rééchantillonnage
        short[] last = new short[outCh];
        int decRate = inRate, decCh = inCh;
        boolean eosSent = false;
        try {
            while (!encDone) {
                if (!inDone) {
                    int ib = dec.dequeueInputBuffer(TIMEOUT);
                    if (ib >= 0) {
                        int n = ex.readSampleData(dec.getInputBuffer(ib), 0);
                        if (n < 0) {
                            dec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            dec.queueInputBuffer(ib, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                if (!decDone) {
                    int ob = dec.dequeueOutputBuffer(di, TIMEOUT);
                    if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = dec.getOutputFormat();
                        decRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        decCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    } else if (ob >= 0) {
                        if (di.size > 0) {
                            ByteBuffer b = dec.getOutputBuffer(ob).order(ByteOrder.nativeOrder());
                            b.position(di.offset);
                            int frames = di.size / 2 / decCh;
                            short[] pcm = new short[frames * decCh];
                            b.asShortBuffer().get(pcm, 0, pcm.length);
                            // Rééchantillonnage linéaire vers 48 kHz, mélange vers stéréo au plus.
                            double step = decRate / (double) outRate;
                            int cap = (int) (frames / step) + 4;
                            if (pending.length < (pendingLen + cap) * outCh) {
                                short[] np = new short[(pendingLen + cap) * outCh * 2];
                                System.arraycopy(pending, 0, np, 0, pendingLen * outCh);
                                pending = np;
                            }
                            while (srcPos < frames) {
                                int i0 = (int) srcPos;
                                double f = srcPos - i0;
                                for (int c = 0; c < outCh; c++) {
                                    int sc = decCh == 1 ? 0 : c;
                                    int a0 = i0 == 0 ? last[c] : pcm[(i0 - 1) * decCh + sc];
                                    int a1 = pcm[i0 * decCh + sc];
                                    pending[pendingLen * outCh + c] = (short) (a0 + (a1 - a0) * f);
                                }
                                pendingLen++;
                                srcPos += step;
                            }
                            srcPos -= frames;
                            for (int c = 0; c < outCh; c++) last[c] = pcm[(frames - 1) * decCh + (decCh == 1 ? 0 : c)];
                        }
                        dec.releaseOutputBuffer(ob, false);
                        if ((di.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) decDone = true;
                    }
                }
                // Envoi à l'encodeur Opus
                while (pendingLen > 0 || (decDone && pendingLen == 0 && !eosSent)) {
                    int ib = enc.dequeueInputBuffer(0);
                    if (ib < 0) break;
                    ByteBuffer b = enc.getInputBuffer(ib).order(ByteOrder.nativeOrder());
                    int room = b.capacity() / 2 / outCh;
                    int take = Math.min(room, Math.min(pendingLen, 960 * 4));
                    long pts = outFrames * 1_000_000L / outRate;
                    if (take == 0 && decDone) {
                        enc.queueInputBuffer(ib, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        eosSent = true;
                        break;
                    }
                    b.clear();
                    b.asShortBuffer().put(pending, 0, take * outCh);
                    enc.queueInputBuffer(ib, 0, take * outCh * 2, pts, 0);
                    outFrames += take;
                    System.arraycopy(pending, take * outCh, pending, 0, (pendingLen - take) * outCh);
                    pendingLen -= take;
                }
                int eb;
                while ((eb = enc.dequeueOutputBuffer(ei, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (eb == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) store.format = enc.getOutputFormat();
                    else if (eb >= 0) {
                        if ((ei.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) store.add(enc.getOutputBuffer(eb), ei);
                        enc.releaseOutputBuffer(eb, false);
                        if ((ei.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encDone = true;
                            break;
                        }
                    }
                }
                if (decDone && eosSent && !encDone) Thread.sleep(2);
            }
        } finally {
            try { dec.stop(); } catch (Exception ignored) { }
            dec.release();
            try { enc.stop(); } catch (Exception ignored) { }
            enc.release();
            ex.release();
        }
    }

}
