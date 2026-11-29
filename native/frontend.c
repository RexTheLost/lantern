// Lantern: a small libretro frontend for Android (JNI). It loads the mGBA libretro core
// (libmgba_libretro.so, packaged next to this library), runs it a frame at a time for the
// Java side, and hands over the picture (RGB565 -> ARGB_8888 bitmap), the sound (a ring
// buffer of 16-bit stereo samples) and the buttons. Battery saves (.sav) and save states.

#include <jni.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <stdarg.h>
#include <android/bitmap.h>
#include <android/log.h>
#include "libretro.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "Lantern", __VA_ARGS__)

// ---- the core's functions ---------------------------------------------------------------
static void *core;
static void (*core_init)(void);
static void (*core_deinit)(void);
static void (*core_set_environment)(retro_environment_t);
static void (*core_set_video_refresh)(retro_video_refresh_t);
static void (*core_set_audio_sample)(retro_audio_sample_t);
static void (*core_set_audio_sample_batch)(retro_audio_sample_batch_t);
static void (*core_set_input_poll)(retro_input_poll_t);
static void (*core_set_input_state)(retro_input_state_t);
static bool (*core_load_game)(const struct retro_game_info *);
static void (*core_unload_game)(void);
static void (*core_run)(void);
static void (*core_reset)(void);
static void (*core_get_system_av_info)(struct retro_system_av_info *);
static size_t (*core_serialize_size)(void);
static bool (*core_serialize)(void *, size_t);
static bool (*core_unserialize)(const void *, size_t);
static void *(*core_get_memory_data)(unsigned);
static size_t (*core_get_memory_size)(unsigned);

// ---- state ------------------------------------------------------------------------------
static char system_dir[512], save_dir[512];
static uint16_t frame[256 * 224];   // RGB565, the last frame (GBA 240x160, GB 160x144)
static unsigned frame_w = 240, frame_h = 160;
static volatile uint32_t buttons;   // RETRO_DEVICE_ID_JOYPAD_* bits
static uint8_t *rom_data;
static size_t rom_size;

#define AUDIO_FRAMES 16384          // stereo frames in the ring buffer
static int16_t audio_ring[AUDIO_FRAMES * 2];
static volatile unsigned audio_read, audio_write;
static int audio_muted;             // fast-forward: drop the sound

// ---- callbacks --------------------------------------------------------------------------
static void log_cb(enum retro_log_level level, const char *fmt, ...) {
	char buf[512];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(buf, sizeof buf, fmt, ap);
	va_end(ap);
	LOG("core: %s", buf);
}

static bool environment(unsigned cmd, void *data) {
	switch (cmd) {
	case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
		((struct retro_log_callback *) data)->log = log_cb;
		return true;
	case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
		return *(enum retro_pixel_format *) data == RETRO_PIXEL_FORMAT_RGB565;
	case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
		*(const char **) data = system_dir;
		return true;
	case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
		*(const char **) data = save_dir;
		return true;
	case RETRO_ENVIRONMENT_GET_CAN_DUPE:
		*(bool *) data = true;
		return true;
	case RETRO_ENVIRONMENT_GET_VARIABLE:
		((struct retro_variable *) data)->value = NULL;   // the core's defaults
		return false;
	case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
		*(bool *) data = false;
		return true;
	default:
		return false;
	}
}

static void video_refresh(const void *data, unsigned width, unsigned height, size_t pitch) {
	if (!data)
		return;                     // a duped frame: keep the last one
	if (width > 256) width = 256;
	if (height > 224) height = 224;
	frame_w = width;
	frame_h = height;
	for (unsigned y = 0; y < height; y++)
		memcpy(frame + y * width, (const uint8_t *) data + y * pitch, width * 2);
}

static void audio_push(int16_t l, int16_t r) {
	unsigned next = (audio_write + 1) % AUDIO_FRAMES;
	if (next == audio_read)
		return;                     // full: drop
	audio_ring[audio_write * 2] = l;
	audio_ring[audio_write * 2 + 1] = r;
	audio_write = next;
}

static void audio_sample(int16_t l, int16_t r) {
	if (!audio_muted)
		audio_push(l, r);
}

static size_t audio_sample_batch(const int16_t *data, size_t frames) {
	if (!audio_muted)
		for (size_t i = 0; i < frames; i++)
			audio_push(data[i * 2], data[i * 2 + 1]);
	return frames;
}

static void input_poll(void) {}

static int16_t input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
	if (port || device != RETRO_DEVICE_JOYPAD)
		return 0;
	if (id == RETRO_DEVICE_ID_JOYPAD_MASK)
		return (int16_t) buttons;
	return (buttons >> id) & 1;
}

// ---- loading ----------------------------------------------------------------------------
#define SYM(name) do { *(void **) &core_##name = dlsym(core, "retro_" #name); \
	if (!core_##name) { LOG("missing retro_%s", #name); return JNI_FALSE; } } while (0)

static char sav_path[1024];

static void save_battery(void) {
	if (!core || !sav_path[0])
		return;
	size_t size = core_get_memory_size(RETRO_MEMORY_SAVE_RAM);
	void *data = core_get_memory_data(RETRO_MEMORY_SAVE_RAM);
	if (!size || !data)
		return;
	FILE *f = fopen(sav_path, "wb");
	if (f) {
		fwrite(data, 1, size, f);
		fclose(f);
	}
}

static void load_battery(void) {
	size_t size = core_get_memory_size(RETRO_MEMORY_SAVE_RAM);
	void *data = core_get_memory_data(RETRO_MEMORY_SAVE_RAM);
	if (!size || !data)
		return;
	FILE *f = fopen(sav_path, "rb");
	if (f) {
		fread(data, 1, size, f);
		fclose(f);
	}
}

JNIEXPORT jboolean JNICALL
Java_app_lantern_Core_load(JNIEnv *env, jclass cls, jstring jrom, jstring jsav, jstring jsys) {
	const char *rom = (*env)->GetStringUTFChars(env, jrom, NULL);
	const char *sav = (*env)->GetStringUTFChars(env, jsav, NULL);
	const char *sys = (*env)->GetStringUTFChars(env, jsys, NULL);
	snprintf(sav_path, sizeof sav_path, "%s", sav);
	snprintf(system_dir, sizeof system_dir, "%s", sys);
	snprintf(save_dir, sizeof save_dir, "%s", sys);
	jboolean ok = JNI_FALSE;

	if (!core) {
		core = dlopen("libmgba_libretro.so", RTLD_NOW);
		if (!core) {
			LOG("dlopen: %s", dlerror());
			goto done;
		}
		SYM(init); SYM(deinit); SYM(set_environment); SYM(set_video_refresh);
		SYM(set_audio_sample); SYM(set_audio_sample_batch); SYM(set_input_poll);
		SYM(set_input_state); SYM(load_game); SYM(unload_game); SYM(run); SYM(reset);
		SYM(get_system_av_info); SYM(serialize_size); SYM(serialize); SYM(unserialize);
		SYM(get_memory_data); SYM(get_memory_size);
		core_set_environment(environment);
		core_init();
		core_set_video_refresh(video_refresh);
		core_set_audio_sample(audio_sample);
		core_set_audio_sample_batch(audio_sample_batch);
		core_set_input_poll(input_poll);
		core_set_input_state(input_state);
	}

	FILE *f = fopen(rom, "rb");
	if (!f) {
		LOG("can't open %s", rom);
		goto done;
	}
	fseek(f, 0, SEEK_END);
	rom_size = ftell(f);
	fseek(f, 0, SEEK_SET);
	free(rom_data);
	rom_data = malloc(rom_size);
	fread(rom_data, 1, rom_size, f);
	fclose(f);

	struct retro_game_info info = { rom, rom_data, rom_size, NULL };
	if (!core_load_game(&info)) {
		LOG("the core couldn't load %s", rom);
		goto done;
	}
	load_battery();
	audio_read = audio_write = 0;
	ok = JNI_TRUE;
done:
	(*env)->ReleaseStringUTFChars(env, jrom, rom);
	(*env)->ReleaseStringUTFChars(env, jsav, sav);
	(*env)->ReleaseStringUTFChars(env, jsys, sys);
	return ok;
}

JNIEXPORT void JNICALL
Java_app_lantern_Core_unload(JNIEnv *env, jclass cls) {
	if (!core)
		return;
	save_battery();
	core_unload_game();
}

JNIEXPORT jdouble JNICALL
Java_app_lantern_Core_fps(JNIEnv *env, jclass cls) {
	struct retro_system_av_info av;
	core_get_system_av_info(&av);
	return av.timing.fps;
}

JNIEXPORT jdouble JNICALL
Java_app_lantern_Core_sampleRate(JNIEnv *env, jclass cls) {
	struct retro_system_av_info av;
	core_get_system_av_info(&av);
	return av.timing.sample_rate;
}

JNIEXPORT void JNICALL
Java_app_lantern_Core_run(JNIEnv *env, jclass cls, jint frames) {
	// frames > 1: fast-forward (the sound of the extra frames is dropped)
	for (int i = 0; i < frames; i++) {
		audio_muted = i < frames - 1;
		core_run();
	}
	audio_muted = 0;
}

JNIEXPORT void JNICALL
Java_app_lantern_Core_reset(JNIEnv *env, jclass cls) {
	core_reset();
}

JNIEXPORT void JNICALL
Java_app_lantern_Core_setButtons(JNIEnv *env, jclass cls, jint mask) {
	buttons = (uint32_t) mask;
}

JNIEXPORT jint JNICALL
Java_app_lantern_Core_frameWidth(JNIEnv *env, jclass cls) { return frame_w; }

JNIEXPORT jint JNICALL
Java_app_lantern_Core_frameHeight(JNIEnv *env, jclass cls) { return frame_h; }

JNIEXPORT void JNICALL
Java_app_lantern_Core_copyFrame(JNIEnv *env, jclass cls, jobject bitmap) {
	AndroidBitmapInfo info;
	void *pixels;
	if (AndroidBitmap_getInfo(env, bitmap, &info) < 0 || AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0)
		return;
	unsigned w = frame_w < info.width ? frame_w : info.width;
	unsigned h = frame_h < info.height ? frame_h : info.height;
	for (unsigned y = 0; y < h; y++) {
		uint32_t *out = (uint32_t *) ((uint8_t *) pixels + y * info.stride);
		const uint16_t *in = frame + y * frame_w;
		for (unsigned x = 0; x < w; x++) {
			uint16_t c = in[x];
			uint32_t r = (c >> 11) & 0x1f, g = (c >> 5) & 0x3f, b = c & 0x1f;
			r = (r << 3) | (r >> 2);
			g = (g << 2) | (g >> 4);
			b = (b << 3) | (b >> 2);
			out[x] = 0xff000000u | (b << 16) | (g << 8) | r;   // ARGB_8888 is RGBA in memory
		}
	}
	AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT jint JNICALL
Java_app_lantern_Core_readAudio(JNIEnv *env, jclass cls, jshortArray out, jint max_frames, jfloat volume) {
	// up to max_frames stereo frames into out (scaled by volume 0-1); returns how many
	jshort *dst = (*env)->GetShortArrayElements(env, out, NULL);
	int n = 0;
	while (n < max_frames && audio_read != audio_write) {
		dst[n * 2] = (jshort) (audio_ring[audio_read * 2] * volume);
		dst[n * 2 + 1] = (jshort) (audio_ring[audio_read * 2 + 1] * volume);
		audio_read = (audio_read + 1) % AUDIO_FRAMES;
		n++;
	}
	(*env)->ReleaseShortArrayElements(env, out, dst, 0);
	return n;
}

JNIEXPORT jint JNICALL
Java_app_lantern_Core_audioQueued(JNIEnv *env, jclass cls) {
	return (audio_write + AUDIO_FRAMES - audio_read) % AUDIO_FRAMES;
}

JNIEXPORT jboolean JNICALL
Java_app_lantern_Core_saveState(JNIEnv *env, jclass cls, jstring jpath) {
	size_t size = core_serialize_size();
	void *buf = malloc(size);
	jboolean ok = JNI_FALSE;
	if (buf && core_serialize(buf, size)) {
		const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
		FILE *f = fopen(path, "wb");
		if (f) {
			ok = fwrite(buf, 1, size, f) == size;
			fclose(f);
		}
		(*env)->ReleaseStringUTFChars(env, jpath, path);
	}
	free(buf);
	save_battery();
	return ok;
}

JNIEXPORT jboolean JNICALL
Java_app_lantern_Core_loadState(JNIEnv *env, jclass cls, jstring jpath) {
	const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
	FILE *f = fopen(path, "rb");
	jboolean ok = JNI_FALSE;
	if (f) {
		fseek(f, 0, SEEK_END);
		size_t size = ftell(f);
		fseek(f, 0, SEEK_SET);
		void *buf = malloc(size);
		if (buf && fread(buf, 1, size, f) == size)
			ok = core_unserialize(buf, size);
		free(buf);
		fclose(f);
	}
	(*env)->ReleaseStringUTFChars(env, jpath, path);
	return ok;
}

JNIEXPORT void JNICALL
Java_app_lantern_Core_saveBattery(JNIEnv *env, jclass cls) {
	save_battery();
}

// full VR mode on Meta Quest (it reads the last frame above)
#include "vr.c"
