/*
 * Copyright 2026 TEDI Elite / Client Customization
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.traccar.protocol;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.model.Position;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

final class Ais140PositionFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(Ais140PositionFilter.class);

    private Ais140PositionFilter() {
    }

    static Object filter(Object result, String protocolName) {
        if (result instanceof Position position) {
            return shouldDrop(position, protocolName) ? null : position;
        }
        if (result instanceof Collection<?> positions) {
            List<Object> filteredPositions = new ArrayList<>(positions.size());
            for (Object item : positions) {
                if (!(item instanceof Position position) || !shouldDrop(position, protocolName)) {
                    filteredPositions.add(item);
                }
            }
            return filteredPositions.isEmpty() ? null : filteredPositions;
        }
        return result;
    }

    private static boolean shouldDrop(Position position, String protocolName) {
        return isHealthPacket(position) || hasZeroCoordinates(position, protocolName);
    }

    private static boolean isHealthPacket(Position position) {
        return "HEALTH".equals(position.getString("packetType"));
    }

    private static boolean hasZeroCoordinates(Position position, String protocolName) {
        String packetType = position.getString("packetType");
        if ("HEALTH".equals(packetType) || "PARAMETER_CHANGE".equals(packetType)) {
            return false;
        }
        if (position.getLatitude() == 0 && position.getLongitude() == 0) {
            LOGGER.warn("Ignoring {} packet with coordinates (0,0) for device {}", protocolName, position.getDeviceId());
            return true;
        }
        return false;
    }

}
