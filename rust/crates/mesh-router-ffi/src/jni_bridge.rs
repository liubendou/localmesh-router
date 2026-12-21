use crate::RouterBridge;
use jni::objects::{JClass, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;

fn get_str(env: &mut JNIEnv, input: JString) -> String {
    env.get_string(&input)
        .map(|s| s.into())
        .unwrap_or_default()
}

fn to_jstring(env: &JNIEnv, value: String) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeStartMesh(
    mut env: JNIEnv,
    _class: JClass,
    device_name: JString,
    data_dir: JString,
    receive_dir: JString,
    share_dir: JString,
    quic_port: jint,
    discovery_port: jint,
    web_port: jint,
) -> jstring {
    let name = get_str(&mut env, device_name);
    let data = get_str(&mut env, data_dir);
    let recv = get_str(&mut env, receive_dir);
    let share = get_str(&mut env, share_dir);
    let json = RouterBridge::start_mesh(
        &name,
        &data,
        &recv,
        &share,
        quic_port.clamp(0, u16::MAX as i32) as u16,
        discovery_port.clamp(0, u16::MAX as i32) as u16,
        web_port.clamp(0, u16::MAX as i32) as u16,
    );
    to_jstring(&env, json)
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeStopMesh(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::stop_mesh())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeGetMeshInfo(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::get_mesh_info())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeRotatePairingCode(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::rotate_pairing_code())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeGetMeshPeers(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::get_mesh_peers())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeGetMeshEvents(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::get_mesh_events())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativePairWith(
    mut env: JNIEnv,
    _class: JClass,
    addr: JString,
    code: JString,
) -> jstring {
    let a = get_str(&mut env, addr);
    let c = get_str(&mut env, code);
    to_jstring(&env, RouterBridge::pair_with(&a, &c))
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeSendPath(
    mut env: JNIEnv,
    _class: JClass,
    addr: JString,
    path: JString,
) -> jstring {
    let a = get_str(&mut env, addr);
    let p = get_str(&mut env, path);
    to_jstring(&env, RouterBridge::send_path(&a, &p))
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeBroadcastPath(
    mut env: JNIEnv,
    _class: JClass,
    addrs_csv: JString,
    path: JString,
) -> jstring {
    let a = get_str(&mut env, addrs_csv);
    let p = get_str(&mut env, path);
    to_jstring(&env, RouterBridge::broadcast_path(&a, &p))
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeStartRouter(
    mut env: JNIEnv,
    _class: JClass,
    config_json: JString,
) -> jstring {
    let cfg = get_str(&mut env, config_json);
    to_jstring(&env, RouterBridge::start_router(&cfg))
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeStopRouter(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::stop_router())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeGetRouterStatus(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&env, RouterBridge::get_router_status())
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeTestRouterNode(
    mut env: JNIEnv,
    _class: JClass,
    config_json: JString,
) -> jstring {
    let cfg = get_str(&mut env, config_json);
    to_jstring(&env, RouterBridge::test_router_node(&cfg))
}

#[no_mangle]
pub extern "system" fn Java_org_localmesh_router_bridge_MeshRouterBridge_nativeProbePortal(
    mut env: JNIEnv,
    _class: JClass,
    probe_url: JString,
) -> jstring {
    let url = get_str(&mut env, probe_url);
    to_jstring(&env, RouterBridge::probe_portal(&url))
}
