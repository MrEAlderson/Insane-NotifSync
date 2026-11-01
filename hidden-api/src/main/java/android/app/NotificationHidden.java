package android.app;

import android.graphics.drawable.Icon;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(Notification.class)
public class NotificationHidden {

    @RefineAs(Notification.Builder.class)
    public static class Builder {

        public Builder setFlags(int flags) {
            throw new RuntimeException("Stub!");
        }

        public Builder setSmallIcon(Icon icon) {
            throw new RuntimeException("Stub!");
        }
    }

    @RefineAs(Notification.BubbleMetadata.class)
    public static class BubbleMetadata {

        public void setFlags(int flags) {
            throw new RuntimeException("Stub!");
        }

        public int getFlags() {
            throw new RuntimeException("Stub!");
        }
    }
}
