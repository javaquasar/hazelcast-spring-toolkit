import org.slf4j.Logger;

public final class FluentProbe {
    public static void main(String[] args) throws Exception {
        run(args, FluentProbe.class);
    }

    static void run(String[] args, Class<?> consumer) throws Exception {
        Logger logger = LinkageSupport.logger(args, consumer);
        try {
            logger.atInfo();
        } catch (NoSuchMethodError error) {
            var frames = error.getStackTrace();
            if (!"'org.slf4j.spi.LoggingEventBuilder org.slf4j.Logger.atInfo()'".equals(error.getMessage())
                    || frames.length == 0
                    || !FluentProbe.class.getName().equals(frames[0].getClassName())
                    || !"run".equals(frames[0].getMethodName())) {
                throw error;
            }
            LinkageSupport.verdict(args, "atInfo-missing");
            return;
        }
        LinkageSupport.verdict(args, "linked");
    }
}
