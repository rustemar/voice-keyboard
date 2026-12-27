# Keep the preview's speech interface callable from signed instrumentation in minified builds.
-keep class com.tyraen.voicekeyboard.local.LocalPreviewApp {
    public *** selectedRoute(...);
    public *** beginEarly(...);
    public *** transcribe*(...);
}
-keep interface com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech$Early { *; }
-keep class com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig { <init>(...); }
-keep enum com.tyraen.voicekeyboard.core.config.SpeechAuthMode { *; }
