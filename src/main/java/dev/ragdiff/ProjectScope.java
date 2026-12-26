package dev.ragdiff;

/** Scope belongs to one request or one background operation. Never inherit it in executor pools. */
final class ProjectScope implements AutoCloseable {
    private static final ThreadLocal<Long> CURRENT=new ThreadLocal<>();
    private final Long previous=CURRENT.get();
    ProjectScope(long project) {
        if (project<1) throw new IllegalArgumentException("无效项目");
        CURRENT.set(project);
    }
    static long id() {
        Long id=CURRENT.get();
        return id==null ? 1L : id; // legacy local server & CLI
    }
    public void close() {
        if (previous==null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
