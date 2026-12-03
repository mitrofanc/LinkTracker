package com.linktracker.application.service;

import java.net.URI;

final class NotificationLabels {
    private NotificationLabels() {}

    static String telegramMessage(String kind, String title, String url) {
        String heading = "<b>🔔 " + escape(text(kind)) + "</b>\n\n" + escape(title);
        try {
            URI target = URI.create(url);
            if (!"https".equals(target.getScheme()) || target.getUserInfo() != null || target.getPort() != -1
                    || target.getHost() == null) return heading;
            String provider = switch (target.getHost()) {
                case "github.com" -> "GitHub";
                case "gitlab.com" -> "GitLab";
                case "stackoverflow.com" -> "Stack Overflow";
                default -> null;
            };
            if (provider != null) {
                return heading + "\n\n<a href=\"" + escape(target.toASCIIString()) + "\">Открыть в " + provider + " ↗</a>";
            }
        } catch (IllegalArgumentException ignored) {
            return heading;
        }
        return heading;
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static String text(String kind) {
        return switch (kind) {
            case "COMMIT_ADDED" -> "Новый коммит";
            case "ISSUE_CREATED" -> "Новая задача";
            case "ISSUE_CLOSED" -> "Задача закрыта";
            case "ISSUE_REOPENED" -> "Задача открыта снова";
            case "ISSUE_UPDATED" -> "Задача обновлена";
            case "PULL_REQUEST_CREATED" -> "Новый pull request";
            case "PULL_REQUEST_MERGED" -> "Pull request влит";
            case "PULL_REQUEST_CLOSED" -> "Pull request закрыт";
            case "PULL_REQUEST_UPDATED" -> "Pull request обновлён";
            case "PULL_REQUEST_REOPENED" -> "Pull request открыт снова";
            case "MERGE_REQUEST_CREATED" -> "Новый merge request";
            case "MERGE_REQUEST_MERGED" -> "Merge request влит";
            case "MERGE_REQUEST_CLOSED" -> "Merge request закрыт";
            case "MERGE_REQUEST_UPDATED" -> "Merge request обновлён";
            case "MERGE_REQUEST_REOPENED" -> "Merge request открыт снова";
            case "RELEASE_PUBLISHED" -> "Опубликован релиз";
            case "QUESTION_UPDATED" -> "Вопрос обновлён";
            case "ANSWER_CREATED" -> "Новый ответ";
            case "ANSWER_UPDATED" -> "Ответ обновлён";
            case "ANSWER_ACCEPTED" -> "Ответ принят";
            case "COMMENT_CREATED" -> "Новый комментарий";
            case "COMMENT_UPDATED" -> "Комментарий обновлён";
            default -> "Изменение источника";
        };
    }
}
