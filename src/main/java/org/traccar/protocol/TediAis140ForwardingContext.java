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

import org.traccar.model.Position;

import java.util.Collection;

public final class TediAis140ForwardingContext {

    private TediAis140ForwardingContext() {
    }

    public static void attach(Object decoded, byte[] rawData) {
        if (decoded instanceof Position position) {
            position.setTediForwardingData(rawData.clone());
        } else if (decoded instanceof Collection<?> positions) {
            byte[] capturedData = null;
            for (Object item : positions) {
                if (item instanceof Position position) {
                    if (capturedData == null) {
                        capturedData = rawData.clone();
                    }
                    position.setTediForwardingData(capturedData);
                }
            }
        }
    }

    public static byte[] take(Position position) {
        byte[] rawData = position.getTediForwardingData();
        position.setTediForwardingData(null);
        return rawData;
    }
}
