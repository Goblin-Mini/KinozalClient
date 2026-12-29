package com.goblinmini.kinozalclient;

/** Immutable label/value pair used by torrent search filters. */
final class FilterOption {
    final String label;
    final String value;

    FilterOption(String label, String value) {
        this.label = label;
        this.value = value;
    }

    @Override
    public String toString() {
        return label;
    }
}
