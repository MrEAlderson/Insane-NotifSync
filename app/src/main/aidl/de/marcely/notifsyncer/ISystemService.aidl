package de.marcely.notifsyncer;

interface ISystemService {

    void publishNotification(in Notification notification, int notificationId, in NotificationChannel channel, String pkgName,String appName);
}