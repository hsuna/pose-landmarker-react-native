import { NativeEventEmitter, NativeModules } from 'react-native';

const { RNPoseLandmarker } = NativeModules;

if (!RNPoseLandmarker) {
  console.warn('[pose-landmarker-react-native] Native module not found. Did you install and rebuild the app?');
}

const emitter = RNPoseLandmarker ? new NativeEventEmitter(RNPoseLandmarker) : null;

const PoseLandmarker = {
  /**
   * Initialize the landmarker
   * @param {Object} options
   * @param {string} [options.modelPath] Absolute file path to a .task model. If omitted, will try to load from bundled assets.
   * @param {string} [options.modelAssetPath] Asset path to bundled .task model (default 'pose_landmarker_lite.task')
   * @param {('IMAGE'|'VIDEO'|'LIVE_STREAM')} [options.runningMode]
   * @param {number} [options.numPoses]
   * @param {number} [options.minPoseDetectionConfidence]
   * @param {number} [options.minPosePresenceConfidence]
   * @param {number} [options.minTrackingConfidence]
   * @param {boolean} [options.outputSegmentationMasks]
   * @returns {Promise<boolean>}
   */
  init(options = {}) {
    return RNPoseLandmarker.init(options);
  },

  /**
   * Check if the landmarker is initialized
   * @returns {Promise<boolean>}
   */
  isInitialized() {
    return RNPoseLandmarker.isInitialized();
  },

  /**
   * Detect poses from an image file path.
   * @param {string} imagePath Absolute path to image on device storage.
   * @returns {Promise<{poses: Array<{landmarks: Array<{x:number,y:number,z:number,visibility?:number}>, worldLandmarks?: Array<{x:number,y:number,z:number}>}>, timestamp?: number}>}
   */
  detect(imagePath) {
    return RNPoseLandmarker.detect(imagePath);
  },

  /** Detect for a video frame (requires runningMode === 'VIDEO') */
  detectForVideo(imagePath, timestampMs) {
    return RNPoseLandmarker.detectForVideo(imagePath, Number(timestampMs || 0));
  },

  /** Detect for a specific time directly from a video uri/path (Android VIDEO mode) */
  detectForVideoByVideoUrl(videoUri, timestampMs) {
    return RNPoseLandmarker.detectForVideoByVideoUrl(videoUri, Number(timestampMs || 0));
  },

  /** Detect async for live stream (requires runningMode === 'LIVE_STREAM'); results via onResult listener */
  detectAsync(imagePath, timestampMs) {
    return RNPoseLandmarker.detectAsync(imagePath, Number(timestampMs || Date.now()));
  },

  /** Detect async for live stream (requires runningMode === 'LIVE_STREAM'); results via onResult listener */
  detectAsyncByVideoUrl(videoUri, timestampMs) {
    return RNPoseLandmarker.detectAsyncByVideoUrl(videoUri, Number(timestampMs || 0));
  },

  /** Get video metadata: { durationMs, width, height, rotation, frameRate?, frameCount? } */
  getVideoMetadata(videoUri) {
    return RNPoseLandmarker.getVideoMetadata(videoUri);
  },

  /** Close and release native resources */
  close() {
    return RNPoseLandmarker.close();
  },

  /**
   * Subscribe to live stream results (Android only for now)
   * @param {(result: any) => void} listener
   * @returns {() => void} unsubscribe
   */
  onResult(listener) {
    if (!emitter) {
      return () => {};
    }
    const sub = emitter.addListener('poseLandmarkerResult', listener);
    return () => sub.remove();
  },

  onError(listener) {
    if (!emitter) {
      return () => {};
    }
    const sub = emitter.addListener('poseLandmarkerError', listener);
    return () => sub.remove();
  },
};

export default PoseLandmarker;
