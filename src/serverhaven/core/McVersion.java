package serverhaven.core;

/** One entry from Mojang's version manifest. */
public record McVersion(String id, String type, String url, String releaseTime) {
    public boolean isRelease() {
        return "release".equals(type);
    }

    /** Whether this release has known security issues. */
    public boolean hasKnownSecurityIssues() {
        return releaseTime != null && releaseTime.compareTo("2021-12-10") < 0;
    }

    @Override
    public String toString() {
        return isRelease() ? id : id + "  (snapshot)";
    }
}
