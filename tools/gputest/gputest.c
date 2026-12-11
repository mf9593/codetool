/*
 * gputest —— CodeTool GPU 测试（实时离屏渲染 + FPS + 预览帧）
 *
 * 用法：EGL_PLATFORM=surfaceless ./gputest /path/out.ppm
 * 可选环境变量：
 *   GPUTEST_SECONDS=60        运行时长（默认 60 秒）
 *   GPUTEST_STOP_FILE=...     存在该文件时提前停止
 *
 * 运行期间每 0.1 秒把当前帧原子写到 out.ppm（App 轮询显示动画）；
 * 结束输出 RENDERER/VERSION/SECONDS/FRAMES/FPS/STOPPED/PASS。
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>

#ifndef W
#define W 320
#endif
#ifndef H
#define H 320
#endif
#ifndef FRAMES
#define FRAMES 0
#endif

static double now_sec(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

static GLuint compile(GLenum type, const char *src, const char *tag) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[2048];
        glGetShaderInfoLog(s, sizeof(log), NULL, log);
        fprintf(stderr, "shader %s compile failed: %s\n", tag, log);
        exit(2);
    }
    return s;
}

static int write_ppm(const char *path, const unsigned char *rgba) {
    unsigned char *rgb = malloc((size_t)W * H * 3);
    if (!rgb) return 0;
    for (int y = 0; y < H; y++) {
        for (int x = 0; x < W; x++) {
            const unsigned char *s = rgba + ((size_t)(H - 1 - y) * W + x) * 4;
            unsigned char *d = rgb + ((size_t)y * W + x) * 3;
            d[0] = s[0]; d[1] = s[1]; d[2] = s[2];
        }
    }
    char tmp[1200];
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    FILE *fp = fopen(tmp, "wb");
    if (!fp) { free(rgb); return 0; }
    fprintf(fp, "P6\n%d %d\n255\n", W, H);
    fwrite(rgb, 1, (size_t)W * H * 3, fp);
    fclose(fp);
    free(rgb);
    return rename(tmp, path) == 0;
}

int main(int argc, char **argv) {
    setvbuf(stdout, NULL, _IONBF, 0);
    const char *out = argc > 1 ? argv[1] : "/usr/share/tawc/logs/gpu-test.ppm";
    int seconds = 60;
    const char *se = getenv("GPUTEST_SECONDS");
    if (se && atoi(se) > 0) seconds = atoi(se);
    const char *stopPath = getenv("GPUTEST_STOP_FILE");
    double targetFps = 60.0;
    const char *tf = getenv("GPUTEST_TARGET_FPS");
    if (tf && atof(tf) > 1.0) targetFps = atof(tf);
    const double frameInterval = 1.0 / targetFps;

    EGLDisplay d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLint maj, min;
    if (!eglInitialize(d, &maj, &min)) {
        printf("PASS=0\nERROR=eglInitialize 0x%x\n", eglGetError());
        return 1;
    }
    if (!eglBindAPI(EGL_OPENGL_ES_API)) {
        printf("PASS=0\nERROR=eglBindAPI\n");
        return 1;
    }
    EGLint cfgAttr[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE
    };
    EGLConfig cfg; EGLint n = 0;
    if (!eglChooseConfig(d, cfgAttr, &cfg, 1, &n) || n < 1) {
        printf("PASS=0\nERROR=eglChooseConfig\n");
        return 1;
    }
    EGLint ctxAttr[] = { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE };
    EGLContext ctx = eglCreateContext(d, cfg, EGL_NO_CONTEXT, ctxAttr);
    if (ctx == EGL_NO_CONTEXT ||
        !eglMakeCurrent(d, EGL_NO_SURFACE, EGL_NO_SURFACE, ctx)) {
        printf("PASS=0\nERROR=eglCreateContext/makeCurrent 0x%x\n", eglGetError());
        return 1;
    }

    const char *renderer = (const char *)glGetString(GL_RENDERER);
    const char *version = (const char *)glGetString(GL_VERSION);
    printf("RENDERER=%s\nVERSION=%s\n", renderer ? renderer : "?", version ? version : "?");

    GLuint fbo = 0, rb = 0;
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glGenRenderbuffers(1, &rb);
    glBindRenderbuffer(GL_RENDERBUFFER, rb);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8_OES, W, H);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, rb);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        printf("PASS=0\nERROR=fbo incomplete\n");
        return 1;
    }
    glViewport(0, 0, W, H);

    static const char *vs =
        "attribute vec2 pos;\n"
        "varying vec2 uv;\n"
        "void main(){ uv = pos * 0.5 + 0.5; gl_Position = vec4(pos, 0.0, 1.0); }\n";
    static const char *fs =
        "precision mediump float;\n"
        "varying vec2 uv;\n"
        "uniform float t;\n"
        "void main(){\n"
        "  float x = uv.x * 8.0;\n"
        "  float y = uv.y * 8.0;\n"
        "  float v = sin(x + t) + sin(y + t * 0.7) + sin((x + y) * 0.5 + t * 1.3);\n"
        "  vec3 c = vec3(0.5 + 0.5 * sin(v + 0.0),\n"
        "                0.5 + 0.5 * sin(v + 2.1),\n"
        "                0.5 + 0.5 * sin(v + 4.2));\n"
        "  gl_FragColor = vec4(c, 1.0);\n"
        "}\n";
    GLuint v = compile(GL_VERTEX_SHADER, vs, "vs");
    GLuint f = compile(GL_FRAGMENT_SHADER, fs, "fs");
    GLuint p = glCreateProgram();
    glAttachShader(p, v); glAttachShader(p, f);
    glBindAttribLocation(p, 0, "pos");
    glLinkProgram(p);
    GLint linked = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[2048];
        glGetProgramInfoLog(p, sizeof(log), NULL, log);
        printf("PASS=0\nERROR=link: %s\n", log);
        return 1;
    }
    glUseProgram(p);
    GLint uT = glGetUniformLocation(p, "t");
    static const GLfloat quad[] = { -1,-1, 1,-1, -1,1, 1,1 };
    GLuint vbo = 0;
    glGenBuffers(1, &vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, (const void *)0);
    glEnableVertexAttribArray(0);

    unsigned char *rgba = malloc((size_t)W * H * 4);
    if (!rgba) { printf("PASS=0\nERROR=oom\n"); return 1; }

    double t0 = now_sec();
    double nextFrame = t0;
    double lastPreview = -1.0;
    long frames = 0;
    int stopped = 0;
    for (;;) {
        double elapsed = now_sec() - t0;
        if (elapsed >= seconds) break;
        if (stopPath && access(stopPath, F_OK) == 0) {
            stopped = 1;
            break;
        }
        glUniform1f(uT, (float)elapsed * 6.0f);
        glClearColor(0.03f, 0.05f, 0.08f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        frames++;
        // 按目标 FPS 做帧间隔，避免“无上限空转”把总帧数刷到几百万、FPS 失去意义。
        nextFrame += frameInterval;
        double wait = nextFrame - now_sec();
        if (wait > 0) {
            usleep((useconds_t)(wait * 1e6));
        } else if (wait < -0.25) {
            nextFrame = now_sec(); // 明显落后时不追赶，重置节拍
        }
        if (elapsed - lastPreview >= 0.1) {
            lastPreview = elapsed;
            glFinish();
            glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            write_ppm(out, rgba);
        }
    }
    glFinish();
    glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    write_ppm(out, rgba);
    double total = now_sec() - t0;
    double fps = total > 0 ? frames / total : 0;
    printf("TARGET_FPS=%.0f\nSECONDS=%.1f\nFRAMES=%ld\nFPS=%.1f\nSTOPPED=%d\nOUT=%s\nPASS=1\n",
           targetFps, total, frames, fps, stopped, out);
    return 0;
}
