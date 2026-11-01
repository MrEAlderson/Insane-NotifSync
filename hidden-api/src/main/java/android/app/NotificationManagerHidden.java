package android.app;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(NotificationManager.class)
public class NotificationManagerHidden {

    static public /* the fuck */ INotificationManager getService() {
        throw new RuntimeException("Stub!");
    }
}
