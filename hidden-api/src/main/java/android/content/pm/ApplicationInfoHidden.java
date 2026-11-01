package android.content.pm;

import android.content.Context;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(ApplicationInfo.class)
public class ApplicationInfoHidden {

    public void setCodePath(String path) {
        throw new RuntimeException("Stub!");
    }

    public void setBaseCodePath(String path) {
        throw new RuntimeException("Stub!");
    }

    public void setResourcePath(String path) {
        throw new RuntimeException("Stub!");
    }
    public void setBaseResourcePath(String path) {
        throw new RuntimeException("Stub!");
    }
}
