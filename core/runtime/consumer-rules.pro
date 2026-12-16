# These JNI symbols are resolved by class and method name from both app and user services.
-keep,includedescriptorclasses class com.termux.terminal.JNI {
    public static native <methods>;
}
