/*
 * Copyright 2022 - 2026 Anton Tananaev (anton@traccar.org)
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
package org.traccar.storage.query;

import java.util.List;

public class Order {

    private final List<String> columns;
    private final boolean descending;
    private final int limit;
    private final int offset;

    public Order(String column) {
        this(column, false, 0, 0);
    }

    public Order(List<String> columns) {
        this(columns, false, 0, 0);
    }

    public Order(String column, boolean descending, int limit) {
        this(column, descending, limit, 0);
    }

    public Order(String column, boolean descending, int limit, int offset) {
        this(List.of(column), descending, limit, offset);
    }

    public Order(List<String> columns, boolean descending, int limit, int offset) {
        this.columns = columns;
        this.descending = descending;
        this.limit = limit;
        this.offset = offset;
    }

    public List<String> getColumns() {
        return columns;
    }

    public boolean getDescending() {
        return descending;
    }

    public int getLimit() {
        return limit;
    }

    public int getOffset() {
        return offset;
    }

}
