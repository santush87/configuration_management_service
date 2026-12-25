package com.martin.aleksandrov.configuration_management_service.service;

// Cache identities only. Kafka delivery is driven exclusively by committed outbox rows.
record ConfigurationChanged(LookupKey previous, LookupKey current) {}
