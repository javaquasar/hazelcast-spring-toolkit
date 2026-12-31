import com.sun.tools.classfile.Annotation;
import com.sun.tools.classfile.Attribute;
import com.sun.tools.classfile.ClassFile;
import com.sun.tools.classfile.ConstantPool.CONSTANT_Integer_info;
import com.sun.tools.classfile.ConstantPoolException;
import com.sun.tools.classfile.RuntimeVisibleAnnotations_attribute;
import java.io.File;
import java.util.jar.JarFile;

/** Reads class-file metadata without putting the candidate JAR on the classpath. */
class ApiScannerRetention {
    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 17) {
            throw new IllegalStateException("Scanner retention requires JDK 17");
        }
        try (var jar = new JarFile(new File(args[0]), false, JarFile.OPEN_READ, Runtime.version())) {
            for (int i = 1; i < args.length; i++) {
                String name = args[i].replace('.', '/');
                var entry = jar.getJarEntry(name + ".class");
                if (entry == null) {
                    throw new IllegalArgumentException("Missing retained class: " + args[i]);
                }
                try (var input = jar.getInputStream(entry)) {
                    ClassFile type = ClassFile.read(input);
                    if (type.magic != 0xCAFEBABE || !type.getName().equals(name) || !retained(type)) {
                        throw new IllegalArgumentException("Expected @Deprecated(since = \"0.9.0\", "
                                + "forRemoval = false) on " + args[i]);
                    }
                } catch (Exception failure) {
                    throw new IllegalArgumentException("Cannot verify " + args[i], failure);
                }
            }
        }
    }

    private static boolean retained(ClassFile type) throws ConstantPoolException {
        if (!(type.getAttribute(Attribute.RuntimeVisibleAnnotations)
                instanceof RuntimeVisibleAnnotations_attribute visible)) {
            return false;
        }
        var pool = type.constant_pool;
        Annotation deprecated = null;
        for (var annotation : visible.annotations) {
            if (pool.getUTF8Value(annotation.type_index).equals("Ljava/lang/Deprecated;")) {
                if (deprecated != null) {
                    return false;
                }
                deprecated = annotation;
            }
        }
        if (deprecated == null) {
            return false;
        }
        boolean since = false;
        boolean explicitForRemoval = false; // The declared default is false.
        for (var pair : deprecated.element_value_pairs) {
            if (!(pair.value instanceof Annotation.Primitive_element_value value)) {
                return false;
            }
            switch (pool.getUTF8Value(pair.element_name_index)) {
                case "since" -> {
                    if (since || value.tag != 's' || !pool.getUTF8Value(value.const_value_index).equals("0.9.0")) {
                        return false;
                    }
                    since = true;
                }
                case "forRemoval" -> {
                    if (explicitForRemoval || value.tag != 'Z'
                            || !(pool.get(value.const_value_index) instanceof CONSTANT_Integer_info flag)
                            || flag.value != 0) {
                        return false;
                    }
                    explicitForRemoval = true;
                }
                default -> { return false; }
            }
        }
        return since;
    }
}
