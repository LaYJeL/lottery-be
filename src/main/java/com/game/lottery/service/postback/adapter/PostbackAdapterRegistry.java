package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.InternalInvariantException;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * {@link NetworkAdapterType} → {@link PostbackAdapter} (spec 7.2).
 */
@Component
public class PostbackAdapterRegistry {

    private final Map<NetworkAdapterType, PostbackAdapter> adapters = new EnumMap<>(NetworkAdapterType.class);

    public PostbackAdapterRegistry(List<PostbackAdapter> adapters) {
        for (PostbackAdapter adapter : adapters) {
            if (this.adapters.putIfAbsent(adapter.type(), adapter) != null) {
                throw new InternalInvariantException("Two postback adapters for type " + adapter.type());
            }
        }
    }

    /** The adapter of {@code type}; every {@link NetworkAdapterType} has one. */
    public PostbackAdapter get(NetworkAdapterType type) {
        PostbackAdapter adapter = adapters.get(type);
        if (adapter == null) {
            throw new InternalInvariantException("No postback adapter for type " + type);
        }
        return adapter;
    }
}
