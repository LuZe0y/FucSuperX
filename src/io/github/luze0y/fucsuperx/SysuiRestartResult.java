package io.github.luze0y.fucsuperx;

/** Separates su launch, authorization, process lookup and command failures. */
final class SysuiRestartResult {
    enum Kind { SUCCESS, ROOT_REQUIRED, PROCESS_NOT_FOUND, TIMEOUT, SU_UNAVAILABLE, INTERRUPTED, COMMAND_FAILED }

    private SysuiRestartResult() { }

    static Kind fromExitCode(int code) {
        return switch (code) {
            case 0 -> Kind.SUCCESS;
            case 13 -> Kind.ROOT_REQUIRED;
            case 14 -> Kind.PROCESS_NOT_FOUND;
            case -1 -> Kind.TIMEOUT;
            case -2 -> Kind.SU_UNAVAILABLE;
            case -3 -> Kind.INTERRUPTED;
            default -> Kind.COMMAND_FAILED;
        };
    }
}
