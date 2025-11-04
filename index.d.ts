declare module 'pose-landmarker-react-native' {
  export type Point2_5D = { x: number; y: number; z: number; visibility?: number };
  export type Point3D = { x: number; y: number; z: number };
  export interface PoseResult {
    landmarks: Point2_5D[];
    worldLandmarks?: Point3D[];
  }
  export interface DetectResult {
    poses: PoseResult[];
    timestamp?: number;
  }

  const PoseLandmarker: {
    init(options?: {
      modelPath?: string | null;
      modelAssetPath?: string | null;
      runningMode?: 'IMAGE' | 'VIDEO' | 'LIVE_STREAM';
      numPoses?: number;
      minPoseDetectionConfidence?: number;
      minPosePresenceConfidence?: number;
      minTrackingConfidence?: number;
      outputSegmentationMasks?: boolean;
    }): Promise<boolean>;
    isInitialized(): Promise<boolean>;
    detect(imagePath: string): Promise<DetectResult>;
    detectForVideo(imagePath: string, timestampMs: number): Promise<DetectResult>;
    detectForVideoByVideoUrl(videoUri: string, timestampMs: number): Promise<DetectResult>;
    detectAsync(imagePath: string, timestampMs: number): Promise<boolean>;
    detectAsyncByVideoUrl(videoUri: string, timestampMs: number): Promise<boolean>;
    /** Get basic video metadata */
    getVideoMetadata(videoUri: string): Promise<{
      durationMs?: number;
      width?: number;
      height?: number;
      rotation?: number;
      frameRate?: number;
      frameCount?: number;
    }>;
    close(): Promise<boolean>;
    onResult(listener: (result: DetectResult) => void): () => void;
    onError(listener: (error: { code?: string; message?: string }) => void): () => void;
  };
  export default PoseLandmarker;
}
