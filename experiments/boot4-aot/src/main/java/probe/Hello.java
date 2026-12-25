package probe;

public final class Hello {
    public static void main(String[] args) {
        if (!"runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            throw new IllegalStateException("Expected a native process");
        }
        System.out.println("NATIVE_CONTROL_OK");
    }
}
