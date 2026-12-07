#define _POSIX_C_SOURCE 200809L
#include "btstack_config.h"
#include "btstack_event.h"
#include "btstack_memory.h"
#include "btstack_util.h"
#include "gap.h"
#include "hci.h"
#include "l2cap.h"
#include "ble/att_db.h"
#include "ble/att_db_util.h"
#include "ble/att_server.h"
#include "ble/sm.h"
#include "btstack_run_loop_posix.h"
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

enum {
    CONFIGURE = 0x10, SERVER_VALUE = 0x11, STOP_ADV = 0x12,
    DISCONNECT = 0x13, STOP = 0x14, START = 0x15, QUIET_BLE = 0x16,
    SET_NAME = 0x17, SET_SCAN_RESPONSE = 0x18,
    STATUS = 0x80, READY = 0x81, CONNECTED = 0x82,
    CLIENT_VALUE = 0x83, DISCONNECTED = 0x84, CONTROLLER_READY = 0x85,
    BLE_IDLE = 0x86, BLE_UNAVAILABLE = 0x87
};
#define VALUE_LIMIT 1024
#define FRAME_LIMIT 2048

static void (*receive_hci)(uint8_t, uint8_t *, uint16_t);
static btstack_data_source_t input_source;
static btstack_timer_source_t startup_timer;
static btstack_packet_callback_registration_t events, sm_events;
static hci_con_handle_t connection = HCI_CON_HANDLE_INVALID;
static bd_addr_t peer;
static uint16_t device_name_handle, client_handle, server_handle, ccc_handle, ccc;
static uint8_t client_value[VALUE_LIMIT], server_value[VALUE_LIMIT], prepared_mask[VALUE_LIMIT];
static uint16_t prepared_length, server_length;
static uint8_t advertisement[31], scan_response[31], adv_length, scan_length;
static char local_name[16 + 1] = "MiAuto E01";
static uint8_t service_uuids[48];
static uint8_t input_buffer[FRAME_LIMIT + 3];
static size_t input_used;
static bool configured, starting, powered, advertise_wanted, ready_reported, send_pending;
static bool enabling_advertisement, advertising, advertisement_command_pending;
static bool ble_handoff, ble_idle_pending;
static bool ccc_written, client_requested;
static void queue_server_value(void);

static void emit(uint8_t type, const uint8_t *data, uint16_t size) {
    uint8_t header[] = { type, (uint8_t)size, (uint8_t)(size >> 8) };
    if (fwrite(header, 1, sizeof(header), stdout) != sizeof(header) ||
        (size && fwrite(data, 1, size, stdout) != size) || fflush(stdout)) {
        _exit(1);
    }
}

static void status(const char *message) {
    emit(STATUS, (const uint8_t *)message, (uint16_t)strlen(message));
}

static void timeout(btstack_timer_source_t *timer) {
    (void)timer;
    status("USB Bluetooth initialization timed out.");
    btstack_run_loop_trigger_exit();
}

static void start_controller(void) {
    if (starting) return;
    starting = true;
    startup_timer.process = timeout;
    btstack_run_loop_set_timer(&startup_timer, 15000);
    btstack_run_loop_add_timer(&startup_timer);
    hci_power_control(HCI_POWER_ON);
}

static void check_ble_idle(void) {
    if (!ble_idle_pending || advertisement_command_pending || advertising ||
        connection != HCI_CON_HANDLE_INVALID) return;
    ble_idle_pending = false;
    emit(BLE_IDLE, NULL, 0);
}

static void clear_prepared(void) {
    prepared_length = 0;
    memset(prepared_mask, 0, sizeof(prepared_mask));
}

static uint16_t read_value(hci_con_handle_t handle, uint16_t attribute,
                           uint16_t offset, uint8_t *buffer, uint16_t size) {
    (void)handle;
    if (attribute == device_name_handle) {
        return att_read_callback_handle_blob((const uint8_t *)local_name, strlen(local_name), offset, buffer, size);
    }
    if (attribute == ccc_handle) {
        return att_read_callback_handle_little_endian_16(ccc, offset, buffer, size);
    }
    if (attribute == server_handle) {
        return att_read_callback_handle_blob(server_value, server_length, offset, buffer, size);
    }
    return 0;
}

static void deliver_client(const uint8_t *bytes, uint16_t size) {
    uint8_t payload[VALUE_LIMIT + 6];
    client_requested = true;
    memcpy(payload, peer, 6);
    memcpy(payload + 6, bytes, size);
    emit(CLIENT_VALUE, payload, size + 6);
}

static int write_value(hci_con_handle_t handle, uint16_t attribute, uint16_t transaction,
                       uint16_t offset, uint8_t *bytes, uint16_t size) {
    (void)handle;
    if (transaction == ATT_TRANSACTION_MODE_CANCEL) {
        clear_prepared();
        return 0;
    }
    if (transaction == ATT_TRANSACTION_MODE_VALIDATE) {
        for (uint16_t i = 0; i < prepared_length; i++) {
            if (!prepared_mask[i]) return ATT_ERROR_INVALID_OFFSET;
        }
        return 0;
    }
    if (transaction == ATT_TRANSACTION_MODE_EXECUTE) {
        if (prepared_length) deliver_client(client_value, prepared_length);
        clear_prepared();
        return 0;
    }
    if (attribute == ccc_handle) {
        if (transaction != ATT_TRANSACTION_MODE_NONE || offset || size != 2) {
            return ATT_ERROR_INVALID_ATTRIBUTE_VALUE_LENGTH;
        }
        uint16_t next = little_endian_read_16(bytes, 0);
        if (next > 3) return ATT_ERROR_VALUE_NOT_ALLOWED;
        ccc_written = true;
        ccc = next;
        status(ccc ? "Phone subscribed to CarWith connection information." : "Phone unsubscribed.");
        queue_server_value();
        return 0;
    }
    if (attribute != client_handle) return ATT_ERROR_WRITE_NOT_PERMITTED;
    if (offset > VALUE_LIMIT || size > VALUE_LIMIT - offset) {
        return ATT_ERROR_INVALID_ATTRIBUTE_VALUE_LENGTH;
    }
    if (transaction == ATT_TRANSACTION_MODE_ACTIVE) {
        memcpy(client_value + offset, bytes, size);
        memset(prepared_mask + offset, 1, size);
        if (offset + size > prepared_length) prepared_length = offset + size;
        return 0;
    }
    if (offset) return ATT_ERROR_INVALID_OFFSET;
    if (!size) return ATT_ERROR_INVALID_ATTRIBUTE_VALUE_LENGTH;
    deliver_client(bytes, size);
    return 0;
}

static uint16_t delivery_mode(void) {
    if (ccc & 2) return 2;
    if (ccc & 1) return 1;
    // The original SDK replies to ClientInfo with a confirmed indication. Keep that
    // request/reply path for peers that never write the subscription descriptor.
    return !ccc_written && client_requested ? 2 : 0;
}

static void send_value(void *context) {
    (void)context;
    send_pending = false;
    uint16_t mode = delivery_mode();
    if (connection == HCI_CON_HANDLE_INVALID || !mode || !server_length) return;
    if (server_length > att_server_get_mtu(connection) - 3) {
        status("Phone MTU is too small for CarWith connection information.");
        return;
    }
    uint8_t result = mode == 2
        ? att_server_indicate(connection, server_handle, server_value, server_length)
        : att_server_notify(connection, server_handle, server_value, server_length);
    if (result) {
        status("Sending CarWith connection information failed.");
    } else {
        status("CarWith connection information sent over USB Bluetooth.");
    }
}
static btstack_context_callback_registration_t send_registration = { .callback = send_value };

static void queue_server_value(void) {
    uint16_t mode = delivery_mode();
    if (connection == HCI_CON_HANDLE_INVALID || !mode || !server_length || send_pending) return;
    send_pending = true;
    uint8_t result = mode == 2
        ? att_server_request_to_send_indication(&send_registration, connection)
        : att_server_request_to_send_notification(&send_registration, connection);
    if (result) {
        send_pending = false;
        status("Unable to queue a GATT notification.");
    }
}

static void att_event(uint8_t type, uint16_t channel, uint8_t *packet, uint16_t size) {
    (void)channel;
    if (type != HCI_EVENT_PACKET || size < 7 || packet[0] != ATT_EVENT_HANDLE_VALUE_INDICATION_COMPLETE ||
        att_event_handle_value_indication_complete_get_conn_handle(packet) != connection ||
        att_event_handle_value_indication_complete_get_attribute_handle(packet) != server_handle) return;
    status(att_event_handle_value_indication_complete_get_status(packet)
        ? "CarWith reply was not confirmed."
        : "Phone confirmed the CarWith reply.");
}

static void advertise(void) {
    if (!powered || !configured) return;
    if (!hci_le_supported()) {
        if (advertise_wanted) {
            status("This USB controller does not support Bluetooth LE.");
            emit(BLE_UNAVAILABLE, NULL, 0);
        }
        return;
    }
    gap_advertisements_set_data(adv_length, advertisement);
    gap_scan_response_set_data(scan_length, scan_response);
    gap_advertisements_enable(advertise_wanted ? 1 : 0);
}

static void packet_handler(uint8_t type, uint16_t channel, uint8_t *packet, uint16_t size) {
    (void)channel;
    if (type != HCI_EVENT_PACKET || size < 2) return;
    switch (hci_event_packet_get_type(packet)) {
        case BTSTACK_EVENT_STATE:
            if (btstack_event_state_get_state(packet) == HCI_STATE_WORKING) {
                powered = true;
                btstack_run_loop_remove_timer(&startup_timer);
                uint8_t capabilities[7] = { hci_le_supported() ? 1 : 0 };
                gap_local_bd_addr(capabilities + 1);
                emit(CONTROLLER_READY, capabilities, sizeof(capabilities));
                bd_addr_t empty = {0};
                gap_advertisements_set_params(0x30, 0x60, 0, 0, empty, 7, 0);
                status("USB Bluetooth controller initialized.");
                advertise();
            }
            break;
        case HCI_EVENT_COMMAND_COMPLETE:
            if (size >= 6 && hci_event_command_complete_get_command_opcode(packet) == 0x200a) {
                advertisement_command_pending = false;
                if (packet[5]) {
                    status("Controller rejected BLE advertising configuration.");
                    emit(BLE_UNAVAILABLE, NULL, 0);
                } else {
                    advertising = enabling_advertisement;
                    if (advertising && advertise_wanted && !ready_reported) {
                        ready_reported = true;
                        emit(READY, NULL, 0);
                    }
                }
                check_ble_idle();
            }
            break;
        case HCI_EVENT_LE_META:
            if (size >= 21 && hci_event_le_meta_get_subevent_code(packet) == HCI_SUBEVENT_LE_CONNECTION_COMPLETE &&
                !hci_subevent_le_connection_complete_get_status(packet)) {
                if (hci_subevent_le_connection_complete_get_role(packet) == 1) advertising = false;
                if (ble_handoff || connection != HCI_CON_HANDLE_INVALID) {
                    gap_disconnect(hci_subevent_le_connection_complete_get_connection_handle(packet));
                    check_ble_idle();
                    break;
                }
                connection = hci_subevent_le_connection_complete_get_connection_handle(packet);
                hci_subevent_le_connection_complete_get_peer_address(packet, peer);
                ccc = 0;
                ccc_written = false;
                client_requested = false;
                server_length = 0;
                clear_prepared();
                emit(CONNECTED, peer, 6);
            }
            break;
        case HCI_EVENT_DISCONNECTION_COMPLETE:
            if (size >= 6 && !hci_event_disconnection_complete_get_status(packet) &&
                hci_event_disconnection_complete_get_connection_handle(packet) == connection) {
                connection = HCI_CON_HANDLE_INVALID;
                ccc = 0;
                ccc_written = false;
                client_requested = false;
                server_length = 0;
                send_pending = false;
                clear_prepared();
                emit(DISCONNECTED, peer, 6);
                advertise();
                check_ble_idle();
            }
            break;
        case SM_EVENT_JUST_WORKS_REQUEST:
            sm_just_works_confirm(sm_event_just_works_request_get_handle(packet));
            break;
        default:
            break;
    }
}

static int transport_open(void) { return 0; }
static int transport_close(void) { return 0; }
static void transport_register(void (*handler)(uint8_t, uint8_t *, uint16_t)) { receive_hci = handler; }
static int transport_send(uint8_t type, uint8_t *packet, int size) {
    if (size < 0 || size > FRAME_LIMIT) return -1;
    if (type == HCI_COMMAND_DATA_PACKET && size == 4 && little_endian_read_16(packet, 0) == 0x200a) {
        advertisement_command_pending = true;
        enabling_advertisement = packet[3] != 0;
    }
    emit(type, packet, (uint16_t)size);
    return 0;
}
static const hci_transport_t transport = {
    .name = "Android USB Host",
    .open = transport_open,
    .close = transport_close,
    .register_packet_handler = transport_register,
    .send_packet = transport_send,
};

static void configure(const uint8_t *data, uint16_t size) {
    if (size < 50 || data[0] > 31 || data[1] > 31 || size != 50 + data[0] + data[1]) {
        status("Invalid advertising configuration.");
        emit(BLE_UNAVAILABLE, NULL, 0);
        return;
    }
    bool first = !configured;
    bool new_database = first || memcmp(service_uuids, data + 2, 48) != 0;
    if (!first && new_database && connection != HCI_CON_HANDLE_INVALID) {
        status("The GATT service identity changed during an active controller session.");
        emit(BLE_UNAVAILABLE, NULL, 0);
        return;
    }
    memcpy(service_uuids, data + 2, 48);
    adv_length = data[0];
    scan_length = data[1];
    memcpy(advertisement, data + 50, adv_length);
    memcpy(scan_response, data + 50 + adv_length, scan_length);
    advertise_wanted = true;
    ble_handoff = false;
    ready_reported = false;
    if (new_database) {
        att_db_util_init();
        att_db_util_add_service_uuid16(0x1800);
        device_name_handle = att_db_util_add_characteristic_uuid16(0x2a00,
            ATT_PROPERTY_READ | ATT_PROPERTY_DYNAMIC, ATT_SECURITY_NONE, ATT_SECURITY_NONE, NULL, 0);
        att_db_util_add_service_uuid16(0x1801);
        att_db_util_add_service_uuid128(service_uuids);
        client_handle = att_db_util_add_characteristic_uuid128(service_uuids + 16,
            ATT_PROPERTY_WRITE | ATT_PROPERTY_DYNAMIC, ATT_SECURITY_NONE, ATT_SECURITY_NONE, NULL, 0);
        server_handle = att_db_util_add_characteristic_uuid128(service_uuids + 32,
            ATT_PROPERTY_READ | ATT_PROPERTY_NOTIFY | ATT_PROPERTY_INDICATE | ATT_PROPERTY_DYNAMIC,
            ATT_SECURITY_NONE, ATT_SECURITY_NONE, NULL, 0);
        ccc_handle = server_handle + 1;
        if (first) {
            att_server_init(att_db_util_get_address(), read_value, write_value);
            att_server_register_packet_handler(att_event);
        } else {
            att_set_db(att_db_util_get_address());
        }
        configured = true;
    }
    start_controller();
    advertise();
}

static void dispatch(uint8_t type, uint8_t *data, uint16_t size) {
    switch (type) {
        case HCI_EVENT_PACKET:
            if (size >= 2 && size == data[1] + 2 && receive_hci) {
                receive_hci(type, data, size);
            }
            break;
        case HCI_ACL_DATA_PACKET:
            if (size >= 4 && size == little_endian_read_16(data, 2) + 4 && receive_hci) receive_hci(type, data, size);
            break;
        case CONFIGURE:
            configure(data, size);
            break;
        case SERVER_VALUE:
            if (size > VALUE_LIMIT) {
                status("CarWith connection information exceeds the GATT value limit.");
                break;
            }
            memcpy(server_value, data, size);
            server_length = size;
            queue_server_value();
            break;
        case STOP_ADV:
            advertise_wanted = false;
            ready_reported = false;
            if (powered) gap_advertisements_enable(0);
            break;
        case DISCONNECT:
            if (connection != HCI_CON_HANDLE_INVALID) gap_disconnect(connection);
            break;
        case STOP:
            btstack_run_loop_trigger_exit();
            break;
        case START:
            start_controller();
            break;
        case QUIET_BLE:
            ble_handoff = ble_idle_pending = true;
            advertise_wanted = ready_reported = false;
            if (powered && hci_le_supported()) gap_advertisements_enable(0);
            if (connection != HCI_CON_HANDLE_INVALID) gap_disconnect(connection);
            check_ble_idle();
            break;
        case SET_NAME:
            if (size && size < sizeof(local_name) && !memchr(data, 0, size)) {
                memcpy(local_name, data, size);
                local_name[size] = 0;
            }
            break;
        case SET_SCAN_RESPONSE:
            if (configured && size <= sizeof(scan_response)) {
                scan_length = (uint8_t)size;
                memcpy(scan_response, data, size);
                if (powered && advertise_wanted && hci_le_supported()) {
                    gap_scan_response_set_data(scan_length, scan_response);
                }
            }
            break;
        default:
            status("Unsupported USB Bluetooth command.");
            btstack_run_loop_trigger_exit();
    }
}

static void input_ready(btstack_data_source_t *source, btstack_data_source_callback_type_t kind) {
    (void)source; (void)kind;
    ssize_t count = read(STDIN_FILENO, input_buffer + input_used, sizeof(input_buffer) - input_used);
    if (count <= 0) {
        if (count == 0 || (errno != EAGAIN && errno != EINTR)) btstack_run_loop_trigger_exit();
        return;
    }
    input_used += (size_t)count;
    while (input_used >= 3) {
        uint16_t length = little_endian_read_16(input_buffer, 1);
        if (length > FRAME_LIMIT) {
            status("USB BLE frame is too large.");
            btstack_run_loop_trigger_exit();
            return;
        }
        if (input_used < (size_t)length + 3) break;
        dispatch(input_buffer[0], input_buffer + 3, length);
        size_t used = length + 3;
        input_used -= used;
        memmove(input_buffer, input_buffer + used, input_used);
    }
}

int main(void) {
    signal(SIGPIPE, SIG_IGN);
    setvbuf(stdout, NULL, _IONBF, 0);
    int flags = fcntl(STDIN_FILENO, F_GETFL);
    if (flags < 0 || fcntl(STDIN_FILENO, F_SETFL, flags | O_NONBLOCK)) return 1;
    btstack_memory_init();
    btstack_run_loop_init(btstack_run_loop_posix_get_instance());
    hci_init(&transport, NULL);
    l2cap_init();
    sm_init();
    sm_set_io_capabilities(IO_CAPABILITY_NO_INPUT_NO_OUTPUT);
    sm_set_authentication_requirements(0);
    events.callback = packet_handler;
    hci_add_event_handler(&events);
    sm_events.callback = packet_handler;
    sm_add_event_handler(&sm_events);
    input_source.source.fd = STDIN_FILENO;
    input_source.process = input_ready;
    btstack_run_loop_enable_data_source_callbacks(&input_source, DATA_SOURCE_CALLBACK_READ);
    btstack_run_loop_add_data_source(&input_source);
    btstack_run_loop_execute();
    return 0;
}
