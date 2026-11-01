package android.graphics.drawable;

import dev.rikka.tools.refine.RefineAs;

// https://android.googlesource.com/platform/frameworks/base/+/master/graphics/java/android/graphics/drawable/Icon.java
@RefineAs(Icon.class)
public class IconHidden {

    public static final int TYPE_RESOURCE = 1;

    public int getResId() {
        throw new RuntimeException("Stub!");
    }

    public byte[] getDataBytes() {
        throw new RuntimeException("Stub!");
    }

    public int getDataOffset() {
        throw new RuntimeException("Stub!");
    }

    public int getDataLength() {
        throw new RuntimeException("Stub!");
    }
}
