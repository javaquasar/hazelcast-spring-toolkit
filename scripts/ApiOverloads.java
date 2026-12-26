import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/** Source-mode helper: one tab-separated owner and added method name per input line. */
class ApiOverloads {
    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 17) {
            throw new IllegalStateException("API comparison requires JDK 17");
        }
        URL[] urls = new URL[args.length];
        for (int i = 0; i < args.length; i++) {
            urls[i] = Path.of(args[i]).toUri().toURL();
        }
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
             var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
             var output = new PrintWriter(System.out, true, StandardCharsets.UTF_8)) {
            for (String line; (line = input.readLine()) != null;) {
                String[] query = line.split("\t", 2);
                Class<?> owner = Class.forName(query[0], false, loader);
                Set<String> parameters = new TreeSet<>();
                ancestors(owner, query[1], new HashSet<>(), parameters);
                output.println(String.join("\t", parameters));
            }
        }
    }

    private static void ancestors(Class<?> owner, String name, Set<Class<?>> seen, Set<String> result) {
        collect(owner.getSuperclass(), name, seen, result);
        for (Class<?> parent : owner.getInterfaces()) {
            collect(parent, name, seen, result);
        }
    }

    private static void collect(Class<?> type, String name, Set<Class<?>> seen, Set<String> result) {
        if (type == null || !seen.add(type)) {
            return;
        }
        for (Method method : type.getDeclaredMethods()) {
            int flags = method.getModifiers();
            if (!method.getName().equals(name) || method.isBridge() || method.isSynthetic()
                    || !(Modifier.isPublic(flags) || Modifier.isProtected(flags))
                    || (type.isInterface() && Modifier.isStatic(flags))) {
                continue;
            }
            // Return types do not distinguish overloads.
            result.add(MethodType.methodType(void.class, method.getParameterTypes()).descriptorString());
        }
        ancestors(type, name, seen, result);
    }
}
