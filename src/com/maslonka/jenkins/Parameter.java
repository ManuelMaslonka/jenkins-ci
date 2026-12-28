package com.maslonka.jenkins;

import java.util.List;

record Parameter(String name, Type type, String description, String defaultValue, List<String> choices) {
    /** Files, credentials and the like are {@code UNSUPPORTED}: they need the form of Jenkins itself. */
    enum Type { STRING, TEXT, BOOLEAN, CHOICE, PASSWORD, UNSUPPORTED }
}
