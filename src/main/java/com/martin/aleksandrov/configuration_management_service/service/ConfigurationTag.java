package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.exception.PreconditionFailedException;
import org.springframework.http.ETag;

public final class ConfigurationTag {
    private ConfigurationTag() {}

    public static String of(long id, long version) {
        return ETag.quoteETagIfNecessary("json1-" + id + "-" + version);
    }

    static void requireMatch(String header, long id, long version) {
        if (header == null || "*".equals(header.trim())) return;
        var current = ETag.create(of(id, version));
        if (ETag.parse(header).stream().noneMatch(candidate -> candidate.compare(current, true))) {
            throw new PreconditionFailedException();
        }
    }
}
