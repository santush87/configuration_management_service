package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEntry;

record LookupKey(String application, String environment, String configKey) {
    static LookupKey of(ConfigurationEntry entry) {
        return new LookupKey(entry.getApplication(), entry.getEnvironment(), entry.getConfigKey());
    }

    String redisKey() {
        return "cms:lookup:v2:" + escape(application) + ":" + escape(environment) + ":" + escape(configKey);
    }

    private static String escape(String part) {
        return part.replace("%", "%25").replace(":", "%3A");
    }
}
