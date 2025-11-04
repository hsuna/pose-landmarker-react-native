package com.poselandmarker;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.TextUtils;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Base64;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.modules.core.DeviceEventManagerModule;

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.components.containers.Landmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;
// Options is nested in PoseLandmarker in some versions; refer via PoseLandmarker.PoseLandmarkerOptions
import com.google.mediapipe.framework.image.BitmapExtractor;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Optional;
import java.util.ArrayList;
import java.util.List;

public class RNPoseLandmarkerModule extends ReactContextBaseJavaModule {
  public static final String NAME = "RNPoseLandmarker";

  private PoseLandmarker poseLandmarker = null;
  private List<PoseLandmarker> posePool = null;
  private final Object poolLock = new Object();
  private int rrIndex = 0;
  private RunningMode runningMode = RunningMode.IMAGE;

  public RNPoseLandmarkerModule(ReactApplicationContext reactContext) {
    super(reactContext);
  }

  private boolean assetExists(String path) {
    try {
      if (TextUtils.isEmpty(path)) return false;
      getReactApplicationContext().getAssets().open(path).close();
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  @NonNull
  @Override
  public String getName() {
    return NAME;
  }

  private void sendEvent(String eventName, WritableMap params) {
    getReactApplicationContext()
      .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
      .emit(eventName, params);
  }

  // =========================
  // Internal helpers (DRY)
  // =========================

  private PoseLandmarker pickLandmarker() {
    if (posePool != null && posePool.size() > 0) {
      synchronized (poolLock) {
        int idx = rrIndex % posePool.size();
        rrIndex++;
        return posePool.get(idx);
      }
    }
    return poseLandmarker;
  }

  private MediaMetadataRetriever openRetrieverOrThrow(String videoUri) throws Exception {
    if (TextUtils.isEmpty(videoUri)) {
      throw new IllegalArgumentException("videoUri is empty");
    }
    MediaMetadataRetriever retriever = new MediaMetadataRetriever();
    if (videoUri.startsWith("content://")) {
      retriever.setDataSource(getReactApplicationContext(), Uri.parse(videoUri));
    } else if (videoUri.startsWith("file://")) {
      retriever.setDataSource(videoUri.replace("file://", ""));
    } else {
      retriever.setDataSource(videoUri);
    }
    return retriever;
  }

  private Bitmap decodeBitmapOrThrow(String imagePath) throws IOException {
    File file = new File(imagePath);
    if (!file.exists()) {
      throw new IOException("Image file not found: " + imagePath);
    }
    Bitmap bmp;
    try (FileInputStream fis = new FileInputStream(file)) {
      bmp = BitmapFactory.decodeStream(fis);
    }
    if (bmp == null) {
      throw new IOException("Failed to decode image: " + imagePath);
    }
    return ensureArgb8888(bmp);
  }

  private Bitmap frameAtOrThrow(MediaMetadataRetriever retriever, double timestampMs) {
    long tsUs = (long) (timestampMs * 1000); // microseconds
    Bitmap bmp = retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST);
    if (bmp == null) {
      throw new IllegalStateException("Failed to retrieve frame at: " + timestampMs + "ms");
    }
    return ensureArgb8888(bmp);
  }

  private MPImage mpImageFrom(Bitmap bitmap) {
    // Bitmap should be ARGB_8888 already
    return new BitmapImageBuilder(bitmap).build();
  }

  private static String mpImageToBase64(MPImage image) {
   if (image == null) return null;
    Bitmap bmp = BitmapExtractor.extract(image);
    if (bmp == null) return null;
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    bmp.compress(Bitmap.CompressFormat.PNG, 100, baos);
    byte[] data = baos.toByteArray();
    return Base64.encodeToString(data, Base64.NO_WRAP);
  }

  private WritableMap resultToMap(PoseLandmarkerResult result, MPImage inputImage) {
    WritableMap jsResult = Arguments.createMap();
    WritableArray posesArray = Arguments.createArray();

    if (result != null && result.landmarks() != null) {
      for (int i = 0; i < result.landmarks().size(); i++) {
        WritableMap poseMap = Arguments.createMap();

        WritableArray lmArray = Arguments.createArray();
        for (int j = 0; j < result.landmarks().get(i).size(); j++) {
          NormalizedLandmark pt = result.landmarks().get(i).get(j);
          WritableMap ptMap = Arguments.createMap();
          ptMap.putDouble("x", pt.x());
          ptMap.putDouble("y", pt.y());
          ptMap.putDouble("z", pt.z());
          Optional<Float> visOpt = pt.visibility();
          if (visOpt != null && visOpt.isPresent()) {
            ptMap.putDouble("visibility", visOpt.get());
          }
          lmArray.pushMap(ptMap);
        }
        poseMap.putArray("landmarks", lmArray);

        if (result.worldLandmarks() != null && result.worldLandmarks().size() > i) {
          WritableArray worldArray = Arguments.createArray();
          for (int j = 0; j < result.worldLandmarks().get(i).size(); j++) {
            Landmark wpt = result.worldLandmarks().get(i).get(j);
            WritableMap wMap = Arguments.createMap();
            wMap.putDouble("x", wpt.x());
            wMap.putDouble("y", wpt.y());
            wMap.putDouble("z", wpt.z());
            worldArray.pushMap(wMap);
          }
          poseMap.putArray("worldLandmarks", worldArray);
        }

        posesArray.pushMap(poseMap);
      }
    }
    jsResult.putArray("poses", posesArray);

    if (result != null) {
      jsResult.putLong("timestamp", result.timestampMs());
    }

    if (inputImage != null) {
      WritableMap imageMap = Arguments.createMap();
      imageMap.putInt("width", inputImage.getWidth());
      imageMap.putInt("height", inputImage.getHeight());
      imageMap.putString("base64", mpImageToBase64(inputImage));
      jsResult.putMap("image", imageMap);
    }
    return jsResult;
  }

  private Bitmap ensureArgb8888(Bitmap bitmap) {
    if (bitmap == null) return null;
    if (bitmap.getConfig() == Bitmap.Config.ARGB_8888) return bitmap;
    Bitmap converted = bitmap.copy(Bitmap.Config.ARGB_8888, false);
    if (converted != null) return converted;
    Bitmap argb = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(), Bitmap.Config.ARGB_8888);
    new android.graphics.Canvas(argb).drawBitmap(bitmap, 0f, 0f, null);
    return argb;
  }

  @ReactMethod
  public void init(ReadableMap options, Promise promise) {
    try {
      BaseOptions.Builder baseOptionsBuilder = BaseOptions.builder();
      String modelPath = null;
      String modelAssetPath = null;
      if (options != null) {
        if (options.hasKey("modelPath") && !options.isNull("modelPath")) {
          modelPath = options.getString("modelPath");
        }
        if (options.hasKey("modelAssetPath") && !options.isNull("modelAssetPath")) {
          modelAssetPath = options.getString("modelAssetPath");
        }
      }

      if (!TextUtils.isEmpty(modelPath)) {
        // Load model from file path into buffer
        File modelFile = new File(modelPath);
        if (!modelFile.exists()) {
          promise.reject("MODEL_NOT_FOUND", "Model file not found: " + modelPath);
          return;
        }
        try (FileInputStream fis = new FileInputStream(modelFile);
             FileChannel channel = fis.getChannel()) {
          MappedByteBuffer buffer = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
          baseOptionsBuilder.setModelAssetBuffer(buffer);
        }
      } else {
        // Try bundled asset default file name or provided asset path
        // MediaPipe requires a '/' in the asset path; default to models/pose_landmarker_lite.task
        String assetPath = TextUtils.isEmpty(modelAssetPath) ? "models/pose_landmarker_lite.task" : modelAssetPath;
        if (!assetExists(assetPath)) {
          // Fallback to root-level asset for compatibility
          String alt = "pose_landmarker_lite.task";
          if (TextUtils.isEmpty(modelAssetPath) && assetExists(alt)) {
            assetPath = alt;
          } else {
            promise.reject("ASSET_NOT_FOUND", "Model asset not found at '" + assetPath + "'" +
              (TextUtils.isEmpty(modelAssetPath) ? " or '" + alt + "'" : "") + ".");
            return;
          }
        }
        baseOptionsBuilder.setModelAssetPath(assetPath);
      }

      PoseLandmarker.PoseLandmarkerOptions.Builder optBuilder = PoseLandmarker.PoseLandmarkerOptions.builder()
        .setBaseOptions(baseOptionsBuilder.build());

      // Running mode
      runningMode = RunningMode.IMAGE;
      if (options != null && options.hasKey("runningMode") && !options.isNull("runningMode")) {
        String rm = options.getString("runningMode");
        if ("VIDEO".equalsIgnoreCase(rm)) runningMode = RunningMode.VIDEO;
        else if ("LIVE_STREAM".equalsIgnoreCase(rm)) runningMode = RunningMode.LIVE_STREAM;
        else runningMode = RunningMode.IMAGE;
      }
      optBuilder.setRunningMode(runningMode);

      // Thresholds and counts
      if (options != null && options.hasKey("numPoses") && !options.isNull("numPoses")) {
        optBuilder.setNumPoses(options.getInt("numPoses"));
      } else {
        optBuilder.setNumPoses(1);
      }
      if (options != null && options.hasKey("minPoseDetectionConfidence") && !options.isNull("minPoseDetectionConfidence")) {
        optBuilder.setMinPoseDetectionConfidence((float) options.getDouble("minPoseDetectionConfidence"));
      }
      if (options != null && options.hasKey("minPosePresenceConfidence") && !options.isNull("minPosePresenceConfidence")) {
        optBuilder.setMinPosePresenceConfidence((float) options.getDouble("minPosePresenceConfidence"));
      }
      if (options != null && options.hasKey("minTrackingConfidence") && !options.isNull("minTrackingConfidence")) {
        optBuilder.setMinTrackingConfidence((float) options.getDouble("minTrackingConfidence"));
      }
      if (options != null && options.hasKey("outputSegmentationMasks") && !options.isNull("outputSegmentationMasks")) {
        optBuilder.setOutputSegmentationMasks(options.getBoolean("outputSegmentationMasks"));
      }

      if (runningMode == RunningMode.LIVE_STREAM) {
        optBuilder.setResultListener((result, input) -> {
          WritableMap map = resultToMap(result, input);
          sendEvent("poseLandmarkerResult", map);
        });
        optBuilder.setErrorListener((e) -> {
          WritableMap err = Arguments.createMap();
          err.putString("code", "LIVE_STREAM_ERROR");
          err.putString("message", e.getMessage());
          sendEvent("poseLandmarkerError", err);
        });
      }

      PoseLandmarker.PoseLandmarkerOptions built = optBuilder.build();

      // Close previous instances
      if (poseLandmarker != null) {
        try { poseLandmarker.close(); } catch (Exception ignore) {}
        poseLandmarker = null;
      }
      if (posePool != null) {
        for (PoseLandmarker pl : posePool) {
          try { if (pl != null) pl.close(); } catch (Exception ignore) {}
        }
        posePool = null;
      }

      // Worker pool for VIDEO/IMAGE modes (LIVE_STREAM remains single instance due to listeners)
      int numWorkers = 1;
      if (options != null && options.hasKey("numWorkers") && !options.isNull("numWorkers")) {
        try { numWorkers = Math.max(1, options.getInt("numWorkers")); } catch (Exception ignore) {}
      }
      if (runningMode == RunningMode.LIVE_STREAM) {
        numWorkers = 1;
      }

      if (numWorkers > 1) {
        posePool = new ArrayList<>();
        for (int i = 0; i < numWorkers; i++) {
          PoseLandmarker inst = PoseLandmarker.createFromOptions(getReactApplicationContext(), built);
          posePool.add(inst);
        }
        poseLandmarker = posePool.get(0);
        rrIndex = 0;
      } else {
        poseLandmarker = PoseLandmarker.createFromOptions(getReactApplicationContext(), built);
        posePool = null;
      }
      promise.resolve(true);
    } catch (Exception e) {
      promise.reject("INIT_ERROR", e);
    }
  }

  @ReactMethod
  public void isInitialized(Promise promise) {
    promise.resolve(poseLandmarker != null);
  }

  @ReactMethod
  public void detect(String imagePath, Promise promise) {
    if (poseLandmarker == null) {
      promise.reject("NOT_INITIALIZED", "PoseLandmarker is not initialized. Call init() first.");
      return;
    }
    if (runningMode != RunningMode.IMAGE) {
      promise.reject("INVALID_MODE", "detect() is only available in IMAGE mode.");
      return;
    }
    try {
      Bitmap bitmap = decodeBitmapOrThrow(imagePath);
      MPImage mpImage = mpImageFrom(bitmap);
      PoseLandmarkerResult result = poseLandmarker.detect(mpImage);
      promise.resolve(resultToMap(result, mpImage));
      try { bitmap.recycle(); } catch (Exception ignore) {}
    } catch (IOException e) {
      promise.reject("IO_ERROR", e);
    } catch (Exception e) {
      promise.reject("DETECT_ERROR", e);
    }
  }

  @ReactMethod
  public void detectForVideo(String imagePath, double timestampMs, Promise promise) {
    if (poseLandmarker == null) {
      promise.reject("NOT_INITIALIZED", "PoseLandmarker is not initialized. Call init() first.");
      return;
    }
    if (runningMode != RunningMode.VIDEO) {
      promise.reject("INVALID_MODE", "detectForVideo() is only available in VIDEO mode.");
      return;
    }
    try {
      Bitmap bitmap = decodeBitmapOrThrow(imagePath);
      MPImage mpImage = mpImageFrom(bitmap);
      PoseLandmarker inst = pickLandmarker();
      PoseLandmarkerResult result = inst.detectForVideo(mpImage, (long) timestampMs);
      promise.resolve(resultToMap(result, mpImage));
      try { bitmap.recycle(); } catch (Exception ignore) {}
    } catch (IOException e) {
      promise.reject("IO_ERROR", e);
    } catch (Exception e) {
      promise.reject("DETECT_VIDEO_ERROR", e);
    }
  }

  @ReactMethod
  public void detectForVideoByVideoUrl(String videoUri, double timestampMs, Promise promise) {
    if (poseLandmarker == null) {
      promise.reject("NOT_INITIALIZED", "PoseLandmarker is not initialized. Call init() first.");
      return;
    }
    if (runningMode != RunningMode.VIDEO) {
      promise.reject("INVALID_MODE", "detectForVideoByVideoUrl() is only available in VIDEO mode.");
      return;
    }
    MediaMetadataRetriever retriever = null;
    Bitmap bitmap = null;
    try {
      retriever = openRetrieverOrThrow(videoUri);
      bitmap = frameAtOrThrow(retriever, timestampMs);
      MPImage mpImage = mpImageFrom(bitmap);
      PoseLandmarkerResult result = poseLandmarker.detectForVideo(mpImage, (long) timestampMs);
      promise.resolve(resultToMap(result, mpImage));
    } catch (Exception e) {
      promise.reject("DETECT_VIDEO_URL_ERROR", e);
    } finally {
      if (bitmap != null) { try { bitmap.recycle(); } catch (Exception ignore) {} }
      if (retriever != null) { try { retriever.release(); } catch (Exception ignore) {} }
    }
  }

  @ReactMethod
  public void detectAsync(String imagePath, double timestampMs, Promise promise) {
    if (poseLandmarker == null) {
      promise.reject("NOT_INITIALIZED", "PoseLandmarker is not initialized. Call init() first.");
      return;
    }
    if (runningMode != RunningMode.LIVE_STREAM) {
      promise.reject("INVALID_MODE", "detectAsync() is only available in LIVE_STREAM mode.");
      return;
    }
    try {
      Bitmap bitmap = decodeBitmapOrThrow(imagePath);
      MPImage mpImage = mpImageFrom(bitmap);
      poseLandmarker.detectAsync(mpImage, (long) timestampMs);
      promise.resolve(true);
      try { bitmap.recycle(); } catch (Exception ignore) {}
    } catch (IOException e) {
      promise.reject("IO_ERROR", e);
    } catch (Exception e) {
      promise.reject("DETECT_ASYNC_ERROR", e);
    }
  }

  @ReactMethod
  public void detectAsyncByVideoUrl(String videoUri, double timestampMs, Promise promise) {
    if (poseLandmarker == null) {
      promise.reject("NOT_INITIALIZED", "PoseLandmarker is not initialized. Call init() first.");
      return;
    }
    if (runningMode != RunningMode.LIVE_STREAM) {
      promise.reject("INVALID_MODE", "detectAsyncByVideoUrl() is only available in LIVE_STREAM mode.");
      return;
    }
    MediaMetadataRetriever retriever = null;
    Bitmap bitmap = null;
    try {
      retriever = openRetrieverOrThrow(videoUri);
      bitmap = frameAtOrThrow(retriever, timestampMs);
      MPImage mpImage = mpImageFrom(bitmap);
      poseLandmarker.detectAsync(mpImage, (long) timestampMs);
      promise.resolve(true);
    } catch (Exception e) {
      promise.reject("DETECT_ASYNC_VIDEO_URL_ERROR", e);
    } finally {
      if (bitmap != null) { try { bitmap.recycle(); } catch (Exception ignore) {} }
      if (retriever != null) { try { retriever.release(); } catch (Exception ignore) {} }
    }
  }

  /**
   * Get basic video metadata including duration, size, rotation, frame rate and frame count (if available).
   */
  @ReactMethod
  public void getVideoMetadata(String videoUri, Promise promise) {
    MediaMetadataRetriever retriever = null;
    try {
      retriever = openRetrieverOrThrow(videoUri);
      WritableMap res = Arguments.createMap();
      String d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
      String w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
      String h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
      String rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
      String fr = null;
      String fc = null;
      try {
        fr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);
      } catch (Throwable ignore) {}
      try {
        fc = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
      } catch (Throwable ignore) {}

      if (!TextUtils.isEmpty(d)) res.putDouble("durationMs", Double.parseDouble(d));
      if (!TextUtils.isEmpty(w)) res.putDouble("width", Double.parseDouble(w));
      if (!TextUtils.isEmpty(h)) res.putDouble("height", Double.parseDouble(h));
      if (!TextUtils.isEmpty(rot)) res.putDouble("rotation", Double.parseDouble(rot));
      if (!TextUtils.isEmpty(fr)) {
        try { res.putDouble("frameRate", Double.parseDouble(fr)); } catch (Exception ignore) {}
      }
      if (!TextUtils.isEmpty(fc)) {
        try { res.putInt("frameCount", Integer.parseInt(fc)); } catch (Exception ignore) {}
      }

      promise.resolve(res);
    } catch (Exception e) {
      promise.reject("METADATA_ERROR", e);
    } finally {
      if (retriever != null) { try { retriever.release(); } catch (Exception ignore) {} }
    }
  }

  @ReactMethod
  public void close(Promise promise) {
    try {
      if (poseLandmarker != null) {
        poseLandmarker.close();
        poseLandmarker = null;
      }
      promise.resolve(true);
    } catch (Exception e) {
      promise.reject("CLOSE_ERROR", e);
    }
  }
}
