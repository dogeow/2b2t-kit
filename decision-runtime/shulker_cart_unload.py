"""Protect one shulker and unload its ordinary cart through the existing material lease."""
import json
import math
import os
import time
import uuid
from pathlib import Path

from kit_runtime.journal import write_json
from vehicle_observation import read_frame


def _request(client, prefix, ttl):
    state = client.status()
    lease = state.get('supervision_lease') or {}
    if (lease.get('kind') != 'materials' or lease.get('job_session') != client.task
            or lease.get('world_session') != client.world or lease.get('revision') != client.rev
            or state.get('guard_armed') is not True or state.get('guard_pve_only') is not True
            or state.get('guard_busy') or state.get('manual_movement') or state.get('screen')
            or state.get('health_recovery_hold') or state.get('safety_hold', {}).get('active')):
        raise RuntimeError('An idle, guarded, current material lease is required')
    now = int(time.time() * 1000)
    return state, {'id': prefix + uuid.uuid4().hex[:16], 'protocol': 1, 'world_session': client.world,
                   'lease_id': lease['id'], 'task_session': client.task, 'control_revision': client.rev,
                   'player_uuid': state['player_uuid'], 'issued_at': now, 'expires_at': now + ttl}


def _send(client, operation, request, journal):
    journal = Path(journal)
    root = Path(client.root)
    command = root / (operation + '.json')
    receipt_path = root / (operation + '-state.json')
    if command.exists():
        try:
            old = json.loads(command.read_text())
        except ValueError as exc:
            raise RuntimeError(f'Unreadable prior {operation} command; preserve the original intent') from exc
    else:
        old = {}
    try:
        previous = json.loads(receipt_path.read_text()) if receipt_path.exists() else {}
    except (FileNotFoundError, ValueError):
        previous = {}
    if old and old.get('id') != previous.get('id') and old.get('expires_at', 0) >= request['issued_at']:
        raise RuntimeError(f'Pending {operation} has no matching acknowledgement')
    if operation == 'capture-target' and previous.get('active') is True:
        raise RuntimeError('A previous capture already owns target protection')
    if operation == 'shulker-cart-unload' and old.get('cart_uuid') == request['cart_uuid']:
        if old.get('id') != previous.get('id') or previous.get('phase') != 'rejected_preflight':
            raise RuntimeError('Original cart attack still owns this identity')
    with journal.open('x') as f:
        json.dump(request, f)
        f.flush()
        os.fsync(f.fileno())
    write_json(command, request)
    until = time.monotonic() + 5
    while time.monotonic() < until:
        client.status()
        try:
            receipt = json.loads((root / (operation + '-state.json')).read_text())
        except (FileNotFoundError, ValueError):
            receipt = {}
        if receipt.get('id') == request['id'] and receipt.get('time', 0) >= request['issued_at']:
            write_json(journal.with_suffix('.receipt.json'), receipt)
            return receipt
        time.sleep(.1)
    raise RuntimeError(f'Unknown {operation} outcome; preserve the original intent')


def protect_seed(client, seed_uuid, journal):
    """Acquire the exact UUID veto before approaching. Keep the same lease through departure."""
    seed_uuid = str(uuid.UUID(seed_uuid))
    _, request = _request(client, 'seed-', 15000)
    request.update(entity_uuid=seed_uuid, expected_type='minecraft:shulker', purpose='shulker_transport')
    result = _send(client, 'capture-target', request, journal)
    if not (result.get('active') is True and result.get('shulker_transport') is True
            and result.get('entity_uuid') == seed_uuid):
        raise RuntimeError(result.get('state', 'Exact seed protection was not acknowledged'))
    return result


def _released_seed(state, frame, cart_uuid, seed_uuid, stop, sent_at):
    if (not frame or frame['time'] <= sent_at or state.get('time', 0) <= sent_at
            or frame.get('world_session') != state.get('world_session')):
        return None
    for vehicle in frame['vehicles']:
        if vehicle['uuid'] == cart_uuid or any(p['uuid'] == seed_uuid for p in vehicle['passengers']):
            return None
    for entity in state.get('entities', []):
        pos = entity.get('pos', [])
        if (entity.get('uuid') == seed_uuid and entity.get('type') == 'minecraft:shulker'
                and entity.get('health', 0) > 0 and len(pos) == 3
                and all(math.isfinite(v) and math.floor(v) == n for v, n in zip(pos, stop))):
            return entity
    return None


def unload(client, cart_uuid, seed_uuid, stop, journal, *, temporary_wall="west"):
    """Submit a single cart-only axe attack. Confirm removal and the same seed in the stop cell."""
    cart_uuid, seed_uuid = str(uuid.UUID(cart_uuid)), str(uuid.UUID(seed_uuid))
    if not isinstance(stop, (list, tuple)) or len(stop) != 3 or any(type(n) is not int for n in stop):
        raise ValueError('An integer [x,y,z] cart stop is required')
    if temporary_wall not in ('west', 'east', 'north', 'south'):
        raise ValueError('A horizontal temporary attachment wall is required')
    state, request = _request(client, 'unload-', 5000)
    frame = read_frame(client.root, state)
    cart = next((v for v in (frame or {}).get('vehicles', [])
                 if v.get('uuid') == cart_uuid and v.get('type') == 'minecraft:minecart'), None)
    if (not cart or len(cart['passengers']) != 1 or cart['passengers'][0]['uuid'] != seed_uuid
            or cart['passengers'][0].get('type') != 'minecraft:shulker'):
        raise RuntimeError('The exact shulker must be the only observed passenger of the stopped cart')
    request.update(protocol=2, temporary_wall=temporary_wall, server=state['server'], dimension=state['dimension'],
                   input_serial=state['game_interaction']['interaction_serial'],
                   entity_id=cart['id'], cart_uuid=cart_uuid, shulker_uuid=seed_uuid, stop=list(stop))
    receipt = _send(client, 'shulker-cart-unload', request, journal)
    if receipt.get('phase') != 'attack_sent':
        raise RuntimeError(receipt.get('detail') or 'Cart attack was not acknowledged')
    if receipt.get('protocol') != request['protocol']:
        raise RuntimeError(f"Unexpected shulker-cart-unload receipt protocol: {receipt.get('protocol')!r}")
    until = time.monotonic() + 8
    previous = None
    while time.monotonic() < until:
        state = client.status()
        observed = read_frame(client.root, state)
        seed = _released_seed(state, observed, cart_uuid, seed_uuid, stop, receipt['time'])
        if seed:
            stamp = (observed['time'], state['time'])
            if previous is not None and all(a < b for a, b in zip(previous, stamp)):
                result = {'dismounted': True, 'world_session': client.world, 'cart_uuid': cart_uuid,
                          'seed_uuid': seed_uuid, 'stop': list(stop), 'observation_times': [previous, stamp],
                          'seed': seed, 'cart_pickup_verified': False}
                write_json(Path(journal).with_suffix('.outcome.json'), result)
                return result
            if previous is None:
                previous = stamp
        else:
            previous = None
        time.sleep(.15)
    raise RuntimeError('Cart removal and live seed dismount were not both confirmed; do not repeat the attack')
