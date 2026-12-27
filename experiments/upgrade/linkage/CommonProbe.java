public final class CommonProbe {
    public static void main(String[] args) throws Exception {
        LinkageSupport.logger(args, CommonProbe.class).info("Common SLF4J API linkage");
        LinkageSupport.verdict(args, "linked");
    }
}
