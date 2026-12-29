/*
 * Copyright 2026 Danish Emergency Management Agency.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.niord.core.changes;

/**
 * What was done to the thing a {@link ChangeRecord} is about. Stored by name in a plain varchar column, so a new
 * action needs no changeset; a name in use is never renamed.
 */
public enum ChangeAction {
    CREATED,
    UPDATED,
    DELETED,

    /** A user was added to a group */
    JOINED,

    /** A user was removed from a group */
    LEFT,

    /** The next number of a message series was set */
    NEXT_NUMBER
}
