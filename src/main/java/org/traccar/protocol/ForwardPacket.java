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

import org.traccar.model.AttributeMap;
import org.traccar.model.CellTower;
import org.traccar.model.Network;
import org.traccar.model.Position;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

record ForwardPacket(
        long positionId,
        long deviceId,
        String protocol,
        Date fixTime,
        Date deviceTime,
        Date serverTime,
        boolean valid,
        double latitude,
        double longitude,
        double altitude,
        double speed,
        double course,
        Map<String, Object> attributes,
        List<CellTowerData> cellTowers,
        byte[] rawData) {

    ForwardPacket {
        fixTime = copyDate(fixTime);
        deviceTime = copyDate(deviceTime);
        serverTime = copyDate(serverTime);
        attributes = immutableMap(attributes);
        cellTowers = List.copyOf(cellTowers);
        rawData = rawData.clone();
    }

    @Override
    public Date fixTime() {
        return copyDate(fixTime);
    }

    @Override
    public Date deviceTime() {
        return copyDate(deviceTime);
    }

    @Override
    public Date serverTime() {
        return copyDate(serverTime);
    }

    @Override
    public byte[] rawData() {
        return rawData.clone();
    }

    static ForwardPacket from(Position position, byte[] rawData) {
        List<CellTowerData> towers = new ArrayList<>();
        if (position.getNetwork() != null && position.getNetwork().getCellTowers() != null) {
            for (CellTower tower : position.getNetwork().getCellTowers()) {
                towers.add(new CellTowerData(
                        tower.getRadioType(),
                        tower.getCellId(),
                        tower.getLocationAreaCode(),
                        tower.getMobileCountryCode(),
                        tower.getMobileNetworkCode(),
                        tower.getSignalStrength()));
            }
        }
        return new ForwardPacket(
                position.getId(),
                position.getDeviceId(),
                position.getProtocol(),
                position.getFixTime(),
                position.getDeviceTime(),
                position.getServerTime(),
                position.getValid(),
                position.getLatitude(),
                position.getLongitude(),
                position.getAltitude(),
                position.getSpeed(),
                position.getCourse(),
                position.getAttributes(),
                towers,
                rawData);
    }

    Position toPosition() {
        Position position = new Position(protocol);
        position.setDeviceId(deviceId);
        position.setFixTime(fixTime());
        position.setDeviceTime(deviceTime());
        position.setServerTime(serverTime());
        position.setValid(valid);
        position.setLatitude(latitude);
        position.setLongitude(longitude);
        position.setAltitude(altitude);
        position.setSpeed(speed);
        position.setCourse(course);
        position.setAttributes(new AttributeMap(attributes));
        if (!cellTowers.isEmpty()) {
            Network network = new Network();
            LinkedHashSet<CellTower> towers = new LinkedHashSet<>();
            for (CellTowerData data : cellTowers) {
                CellTower tower = new CellTower();
                tower.setRadioType(data.radioType());
                tower.setCellId(data.cellId());
                tower.setLocationAreaCode(data.locationAreaCode());
                tower.setMobileCountryCode(data.mobileCountryCode());
                tower.setMobileNetworkCode(data.mobileNetworkCode());
                if (data.signalStrength() != null) {
                    tower.setSignalStrength(data.signalStrength());
                }
                towers.add(tower);
            }
            network.setCellTowers(towers);
            position.setNetwork(network);
        }
        return position;
    }

    private static Date copyDate(Date value) {
        return value != null ? new Date(value.getTime()) : null;
    }

    private static Map<String, Object> immutableMap(Map<String, Object> source) {
        Map<String, Object> copy = new HashMap<>();
        source.forEach((key, value) -> copy.put(key, immutableValue(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static Object immutableValue(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long || value instanceof Float || value instanceof Double
                || value instanceof BigInteger || value instanceof BigDecimal || value instanceof Instant) {
            return value;
        } else if (value instanceof Date date) {
            return Instant.ofEpochMilli(date.getTime());
        } else if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new HashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), immutableValue(item)));
            return Collections.unmodifiableMap(copy);
        } else if (value instanceof Collection<?> collection) {
            return collection.stream().map(ForwardPacket::immutableValue).toList();
        } else if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            List<Object> copy = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                copy.add(immutableValue(Array.get(value, i)));
            }
            return List.copyOf(copy);
        }
        throw new IllegalArgumentException("Unsupported mutable position attribute: " + value.getClass());
    }

    record CellTowerData(
            String radioType,
            Long cellId,
            Integer locationAreaCode,
            Integer mobileCountryCode,
            Integer mobileNetworkCode,
            Integer signalStrength) {
    }
}
