// Lantern's full VR mode on Meta Quest (included at the end of frontend.c, so it sees the
// last frame). OpenXR with an OpenGL ES context: the game is a quad layer (a floating screen
// 1.4 m in front of where the head was when VR started), drawn by the runtime's compositor,
// so there's no 3D scene to render. The Touch controllers are read through OpenXR actions
// and reported raw (VR_IN_* bits): VrActivity maps them to game buttons from the settings.
// VrActivity calls vrInit once, vrFrame once per headset frame (it waits for the display),
// and vrShutdown; vrFrame returns the VR_IN_* bits | VR_SHOWN, or -1 once the session has
// ended.

#define XR_USE_PLATFORM_ANDROID
#define XR_USE_GRAPHICS_API_OPENGL_ES
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <math.h>

// controller inputs (same numbers as VrControls.java)
enum { VR_IN_A, VR_IN_B, VR_IN_X, VR_IN_Y, VR_IN_LTRIGGER, VR_IN_RTRIGGER, VR_IN_LGRIP,
	VR_IN_RGRIP, VR_IN_LCLICK, VR_IN_RCLICK, VR_IN_MENU, VR_IN_LSTICK /* up, down, left, right */,
	VR_IN_RSTICK = VR_IN_LSTICK + 4, VR_IN_COUNT = VR_IN_RSTICK + 4 };
#define VR_SHOWN (1 << 30)   // the screen was drawn this frame
#define VR_SWAP_W 256
#define VR_SWAP_H 224

static XrInstance vr_instance;
static XrSystemId vr_system;
static XrSession vr_session;
static XrSpace vr_space, vr_view;
static XrPosef vr_screen;     // where the screen floats (in vr_space)
static int vr_placed;          // 0: put it in front of the head on the next frame
static XrSwapchain vr_swapchain;
static XrSwapchainImageOpenGLESKHR vr_images[4];
static uint32_t vr_image_count;
static XrSessionState vr_state = XR_SESSION_STATE_UNKNOWN;
static int vr_running;
static EGLDisplay vr_display;
static EGLContext vr_context;
static EGLSurface vr_surface;
static uint32_t vr_rgba[VR_SWAP_W * VR_SWAP_H];

static XrActionSet vr_set;
static XrAction act_lstick, act_rstick, act_button[VR_IN_MENU + 1];
static XrPath hand_paths[2];

#define XRCHECK(call) do { XrResult r_ = (call); if (XR_FAILED(r_)) { LOG("%s failed: %d", #call, r_); return JNI_FALSE; } } while (0)

static XrPath path(const char *s) {
	XrPath p = XR_NULL_PATH;
	xrStringToPath(vr_instance, s, &p);
	return p;
}

static XrAction make_action(const char *name, XrActionType type) {
	XrActionCreateInfo ci = { XR_TYPE_ACTION_CREATE_INFO };
	ci.actionType = type;
	snprintf(ci.actionName, sizeof ci.actionName, "%s", name);
	snprintf(ci.localizedActionName, sizeof ci.localizedActionName, "%s", name);
	XrAction a = XR_NULL_HANDLE;
	xrCreateAction(vr_set, &ci, &a);
	return a;
}

static jboolean vr_actions(void) {
	XrActionSetCreateInfo si = { XR_TYPE_ACTION_SET_CREATE_INFO };
	snprintf(si.actionSetName, sizeof si.actionSetName, "game");
	snprintf(si.localizedActionSetName, sizeof si.localizedActionSetName, "Game");
	XRCHECK(xrCreateActionSet(vr_instance, &si, &vr_set));
	static const char *names[] = { "a", "b", "x", "y", "left_trigger", "right_trigger",
		"left_grip", "right_grip", "left_stick_click", "right_stick_click", "menu" };
	static const char *inputs[] = { "right/input/a/click", "right/input/b/click", "left/input/x/click",
		"left/input/y/click", "left/input/trigger/value", "right/input/trigger/value",
		"left/input/squeeze/value", "right/input/squeeze/value", "left/input/thumbstick/click",
		"right/input/thumbstick/click", "left/input/menu/click" };
	act_lstick = make_action("left_stick", XR_ACTION_TYPE_VECTOR2F_INPUT);
	act_rstick = make_action("right_stick", XR_ACTION_TYPE_VECTOR2F_INPUT);
	XrActionSuggestedBinding b[VR_IN_MENU + 3];
	char full[96];
	for (int i = 0; i <= VR_IN_MENU; i++) {
		act_button[i] = make_action(names[i], XR_ACTION_TYPE_BOOLEAN_INPUT);
		snprintf(full, sizeof full, "/user/hand/%s", inputs[i]);
		b[i].action = act_button[i];
		b[i].binding = path(full);
	}
	b[VR_IN_MENU + 1].action = act_lstick;
	b[VR_IN_MENU + 1].binding = path("/user/hand/left/input/thumbstick");
	b[VR_IN_MENU + 2].action = act_rstick;
	b[VR_IN_MENU + 2].binding = path("/user/hand/right/input/thumbstick");
	hand_paths[0] = path("/user/hand/left");
	hand_paths[1] = path("/user/hand/right");

	XrInteractionProfileSuggestedBinding sb = { XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING };
	sb.interactionProfile = path("/interaction_profiles/oculus/touch_controller");
	sb.suggestedBindings = b;
	sb.countSuggestedBindings = sizeof b / sizeof b[0];
	XRCHECK(xrSuggestInteractionProfileBindings(vr_instance, &sb));

	XrSessionActionSetsAttachInfo ai = { XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO };
	ai.countActionSets = 1;
	ai.actionSets = &vr_set;
	XRCHECK(xrAttachSessionActionSets(vr_session, &ai));
	return JNI_TRUE;
}

static jboolean vr_egl(void) {
	vr_display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
	eglInitialize(vr_display, NULL, NULL);
	EGLint attrs[] = { EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
		EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_NONE };
	EGLConfig config;
	EGLint n = 0;
	if (!eglChooseConfig(vr_display, attrs, &config, 1, &n) || n < 1) {
		LOG("no EGL config");
		return JNI_FALSE;
	}
	EGLint ctx[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
	vr_context = eglCreateContext(vr_display, config, EGL_NO_CONTEXT, ctx);
	EGLint pb[] = { EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE };
	vr_surface = eglCreatePbufferSurface(vr_display, config, pb);
	if (vr_context == EGL_NO_CONTEXT || !eglMakeCurrent(vr_display, vr_surface, vr_surface, vr_context)) {
		LOG("no EGL context");
		return JNI_FALSE;
	}
	vr_images[0].type = XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR;
	return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_lantern_VrActivity_vrInit(JNIEnv *env, jclass cls, jobject activity) {
	JavaVM *vm;
	(*env)->GetJavaVM(env, &vm);
	jobject act = (*env)->NewGlobalRef(env, activity);

	PFN_xrInitializeLoaderKHR init_loader = NULL;
	XRCHECK(xrGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR", (PFN_xrVoidFunction *) &init_loader));
	XrLoaderInitInfoAndroidKHR li = { XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR };
	li.applicationVM = vm;
	li.applicationContext = act;
	XRCHECK(init_loader((const XrLoaderInitInfoBaseHeaderKHR *) &li));

	const char *exts[] = { XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME, XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME };
	XrInstanceCreateInfoAndroidKHR ai = { XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR };
	ai.applicationVM = vm;
	ai.applicationActivity = act;
	XrInstanceCreateInfo ci = { XR_TYPE_INSTANCE_CREATE_INFO };
	ci.next = &ai;
	snprintf(ci.applicationInfo.applicationName, sizeof ci.applicationInfo.applicationName, "Lantern");
	ci.applicationInfo.applicationVersion = 1;
	ci.applicationInfo.apiVersion = XR_MAKE_VERSION(1, 0, 34);
	ci.enabledExtensionCount = 2;
	ci.enabledExtensionNames = exts;
	XRCHECK(xrCreateInstance(&ci, &vr_instance));

	XrSystemGetInfo sg = { XR_TYPE_SYSTEM_GET_INFO };
	sg.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
	XRCHECK(xrGetSystem(vr_instance, &sg, &vr_system));

	PFN_xrGetOpenGLESGraphicsRequirementsKHR reqs_fn = NULL;
	XRCHECK(xrGetInstanceProcAddr(vr_instance, "xrGetOpenGLESGraphicsRequirementsKHR", (PFN_xrVoidFunction *) &reqs_fn));
	XrGraphicsRequirementsOpenGLESKHR reqs = { XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR };
	XRCHECK(reqs_fn(vr_instance, vr_system, &reqs));

	if (!vr_egl())
		return JNI_FALSE;
	EGLint config_id = 0;
	EGLConfig config;
	eglQueryContext(vr_display, vr_context, EGL_CONFIG_ID, &config_id);
	EGLint by_id[] = { EGL_CONFIG_ID, config_id, EGL_NONE };
	EGLint n = 0;
	eglChooseConfig(vr_display, by_id, &config, 1, &n);
	XrGraphicsBindingOpenGLESAndroidKHR gb = { XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR };
	gb.display = vr_display;
	gb.config = config;
	gb.context = vr_context;
	XrSessionCreateInfo sc = { XR_TYPE_SESSION_CREATE_INFO };
	sc.next = &gb;
	sc.systemId = vr_system;
	XRCHECK(xrCreateSession(vr_instance, &sc, &vr_session));

	XrReferenceSpaceCreateInfo rs = { XR_TYPE_REFERENCE_SPACE_CREATE_INFO };
	rs.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
	rs.poseInReferenceSpace.orientation.w = 1;
	XRCHECK(xrCreateReferenceSpace(vr_session, &rs, &vr_space));
	rs.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
	XRCHECK(xrCreateReferenceSpace(vr_session, &rs, &vr_view));
	vr_placed = 0;

	// the screen's swapchain: an RGBA texture the size of the biggest frame
	uint32_t nf = 0;
	int64_t formats[32], format = GL_RGBA8;
	xrEnumerateSwapchainFormats(vr_session, 32, &nf, formats);
	for (uint32_t i = 0; i < nf; i++)
		if (formats[i] == GL_SRGB8_ALPHA8) { format = GL_SRGB8_ALPHA8; break; }
	XrSwapchainCreateInfo sw = { XR_TYPE_SWAPCHAIN_CREATE_INFO };
	sw.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_TRANSFER_DST_BIT;
	sw.format = format;
	sw.sampleCount = 1;
	sw.width = VR_SWAP_W;
	sw.height = VR_SWAP_H;
	sw.faceCount = 1;
	sw.arraySize = 1;
	sw.mipCount = 1;
	XRCHECK(xrCreateSwapchain(vr_session, &sw, &vr_swapchain));
	for (int i = 0; i < 4; i++)
		vr_images[i].type = XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR;
	XRCHECK(xrEnumerateSwapchainImages(vr_swapchain, 4, &vr_image_count, (XrSwapchainImageBaseHeader *) vr_images));

	if (!vr_actions())
		return JNI_FALSE;
	LOG("VR ready");
	return JNI_TRUE;
}

static void vr_events(void) {
	XrEventDataBuffer ev = { XR_TYPE_EVENT_DATA_BUFFER };
	while (xrPollEvent(vr_instance, &ev) == XR_SUCCESS) {
		if (ev.type == XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) {
			vr_state = ((XrEventDataSessionStateChanged *) &ev)->state;
			if (vr_state == XR_SESSION_STATE_READY) {
				XrSessionBeginInfo bi = { XR_TYPE_SESSION_BEGIN_INFO };
				bi.primaryViewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
				if (XR_SUCCEEDED(xrBeginSession(vr_session, &bi)))
					vr_running = 1;
			} else if (vr_state == XR_SESSION_STATE_STOPPING) {
				xrEndSession(vr_session);
				vr_running = 0;
			}
		} else if (ev.type == XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING) {
			vr_placed = 0;   // recentred: bring the screen back in front
		}
		ev.type = XR_TYPE_EVENT_DATA_BUFFER;
	}
}

static int vr_bool(XrAction a) {
	XrActionStateGetInfo gi = { XR_TYPE_ACTION_STATE_GET_INFO };
	gi.action = a;
	XrActionStateBoolean st = { XR_TYPE_ACTION_STATE_BOOLEAN };
	return XR_SUCCEEDED(xrGetActionStateBoolean(vr_session, &gi, &st)) && st.isActive && st.currentState;
}

// a stick as 4 bits: up, down, left, right (diagonals give two)
static int vr_stick(XrAction a) {
	XrActionStateGetInfo gi = { XR_TYPE_ACTION_STATE_GET_INFO };
	gi.action = a;
	XrActionStateVector2f st = { XR_TYPE_ACTION_STATE_VECTOR2F };
	if (XR_FAILED(xrGetActionStateVector2f(vr_session, &gi, &st)) || !st.isActive)
		return 0;
	float x = st.currentState.x, y = st.currentState.y;
	return (y > 0.5f) | (y < -0.5f) << 1 | (x < -0.5f) << 2 | (x > 0.5f) << 3;
}

static int vr_input(void) {
	XrActiveActionSet active = { vr_set, XR_NULL_PATH };
	XrActionsSyncInfo si = { XR_TYPE_ACTIONS_SYNC_INFO };
	si.countActiveActionSets = 1;
	si.activeActionSets = &active;
	if (XR_FAILED(xrSyncActions(vr_session, &si)))
		return 0;
	int m = 0;
	for (int i = 0; i <= VR_IN_MENU; i++)
		if (vr_bool(act_button[i])) m |= 1 << i;
	m |= vr_stick(act_lstick) << VR_IN_LSTICK;
	m |= vr_stick(act_rstick) << VR_IN_RSTICK;
	return m;
}

// The screen 1.4 m ahead of where the head looks (level, at head height), turned to face it.
static void vr_place(XrTime t) {
	XrSpaceLocation loc = { XR_TYPE_SPACE_LOCATION };
	if (XR_FAILED(xrLocateSpace(vr_view, vr_space, t, &loc))
			|| !(loc.locationFlags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT)
			|| !(loc.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT)) {
		vr_screen.orientation = (XrQuaternionf) { 0, 0, 0, 1 };
		vr_screen.position = (XrVector3f) { 0, 0, -1.4f };
		return;   // try again next frame
	}
	XrQuaternionf q = loc.pose.orientation;
	// forward = q * (0, 0, -1)
	float fx = -2 * (q.x * q.z + q.w * q.y);
	float fz = -(1 - 2 * (q.x * q.x + q.y * q.y));
	float len = sqrtf(fx * fx + fz * fz);
	if (len < 0.1f) { fx = 0; fz = -1; } else { fx /= len; fz /= len; }
	float yaw = atan2f(-fx, -fz);
	vr_screen.orientation = (XrQuaternionf) { 0, sinf(yaw / 2), 0, cosf(yaw / 2) };
	vr_screen.position = (XrVector3f) { loc.pose.position.x + fx * 1.4f, loc.pose.position.y, loc.pose.position.z + fz * 1.4f };
	vr_placed = 1;
}

static void vr_upload(void) {
	unsigned w = frame_w, h = frame_h;
	for (unsigned y = 0; y < h; y++)
		for (unsigned x = 0; x < w; x++) {
			uint16_t c = frame[y * w + x];
			uint32_t r = (c >> 11) & 0x1f, g = (c >> 5) & 0x3f, b = c & 0x1f;
			r = (r << 3) | (r >> 2);
			g = (g << 2) | (g >> 4);
			b = (b << 3) | (b >> 2);
			// GL textures start at the bottom row: the game's top row goes last
			vr_rgba[(h - 1 - y) * VR_SWAP_W + x] = 0xff000000u | (b << 16) | (g << 8) | r;
		}
	uint32_t index = 0;
	XrSwapchainImageAcquireInfo aq = { XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO };
	xrAcquireSwapchainImage(vr_swapchain, &aq, &index);
	XrSwapchainImageWaitInfo wi = { XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO };
	wi.timeout = XR_INFINITE_DURATION;
	xrWaitSwapchainImage(vr_swapchain, &wi);
	glBindTexture(GL_TEXTURE_2D, vr_images[index].image);
	glPixelStorei(GL_UNPACK_ROW_LENGTH, VR_SWAP_W);
	glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, vr_rgba);
	glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
	glFlush();
	GLenum err = glGetError();
	if (err != GL_NO_ERROR)
		LOG("GL error %#x uploading the frame", err);
	XrSwapchainImageReleaseInfo rl = { XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO };
	xrReleaseSwapchainImage(vr_swapchain, &rl);
}

JNIEXPORT jint JNICALL
Java_app_lantern_VrActivity_vrFrame(JNIEnv *env, jclass cls) {
	vr_events();
	if (vr_state == XR_SESSION_STATE_EXITING || vr_state == XR_SESSION_STATE_LOSS_PENDING)
		return -1;
	if (!vr_running)
		return 0;
	XrFrameWaitInfo fw = { XR_TYPE_FRAME_WAIT_INFO };
	XrFrameState fs = { XR_TYPE_FRAME_STATE };
	if (XR_FAILED(xrWaitFrame(vr_session, &fw, &fs)))
		return 0;
	XrFrameBeginInfo fb = { XR_TYPE_FRAME_BEGIN_INFO };
	xrBeginFrame(vr_session, &fb);
	int buttons = vr_input();

	XrCompositionLayerQuad quad = { XR_TYPE_COMPOSITION_LAYER_QUAD };
	const XrCompositionLayerBaseHeader *layers[1];
	uint32_t count = 0;
	if (fs.shouldRender) {
		vr_upload();
		float aspect = (float) frame_w / (float) frame_h;
		quad.space = vr_space;
		quad.eyeVisibility = XR_EYE_VISIBILITY_BOTH;
		quad.subImage.swapchain = vr_swapchain;
		quad.subImage.imageRect.offset.x = 0;
		quad.subImage.imageRect.offset.y = 0;
		quad.subImage.imageRect.extent.width = frame_w;
		quad.subImage.imageRect.extent.height = frame_h;
		if (!vr_placed)
			vr_place(fs.predictedDisplayTime);
		quad.pose = vr_screen;
		quad.size.height = 1.0f;
		quad.size.width = 1.0f * aspect;
		layers[count++] = (const XrCompositionLayerBaseHeader *) &quad;
	}
	XrFrameEndInfo fe = { XR_TYPE_FRAME_END_INFO };
	fe.displayTime = fs.predictedDisplayTime;
	fe.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
	fe.layerCount = count;
	fe.layers = layers;
	xrEndFrame(vr_session, &fe);
	return buttons | (count ? VR_SHOWN : 0);
}

JNIEXPORT void JNICALL
Java_app_lantern_VrActivity_vrShutdown(JNIEnv *env, jclass cls) {
	if (vr_session) {
		if (vr_running)
			xrRequestExitSession(vr_session);
		xrDestroySwapchain(vr_swapchain);
		xrDestroySpace(vr_view);
		xrDestroySpace(vr_space);
		xrDestroySession(vr_session);
		vr_session = XR_NULL_HANDLE;
	}
	if (vr_instance) {
		xrDestroyInstance(vr_instance);
		vr_instance = XR_NULL_HANDLE;
	}
	if (vr_display) {
		eglMakeCurrent(vr_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
		eglDestroySurface(vr_display, vr_surface);
		eglDestroyContext(vr_display, vr_context);
		vr_display = 0;
	}
	vr_running = 0;
	vr_state = XR_SESSION_STATE_UNKNOWN;
}
