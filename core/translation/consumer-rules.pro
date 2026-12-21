# libonnxruntime4j_jni.so resolves ai.onnxruntime.* classes by name through JNI.
# R8 cannot see those lookups; stripping or renaming them aborts OrtSession.run().
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
