package android.app;

import android.content.pm.ParceledListSlice;

// https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/notification/NotificationManagerService.java
public interface INotificationManager {

    void createNotificationChannels(String pkg, ParceledListSlice channelsList);

    void enqueueNotificationWithTag(String pkg, String opPkg, String tag, int id, Notification notification, int userId);
}
