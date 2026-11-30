package org.adaptivefit.mobile;

record SettingsSummary(int status, int provider, String model) {
    static SettingsSummary from(CoachSettings.CardConnection connection) {
        int status = switch (connection.status()) {
            case DISCONNECTED -> R.string.coach_card_disconnected;
            case REVOKED -> R.string.coach_card_revoked;
            case KEY_UNREADABLE -> R.string.coach_card_key_unreadable;
            case CONNECTED -> R.string.coach_card_connected;
        };
        int provider = connection.vendor() == null ? 0 : switch (connection.vendor()) {
            case OPENAI -> R.string.coach_card_openai;
            case ANTHROPIC -> R.string.coach_card_anthropic;
        };
        String model = connection.model();
        return new SettingsSummary(status, provider, model == null || model.trim().isEmpty() ? null : model);
    }
}
