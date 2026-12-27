import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

from unittest import mock

from shulker_cart_unload import _released_seed, _send, unload


class ShulkerUnloadOutcomeTest(unittest.TestCase):
    def test_requires_living_same_seed_in_stop_after_real_cart_disappearance(self):
        seed = {'type': 'minecraft:shulker', 'uuid': 'seed', 'health': 3.76, 'pos': [8155.5, 70, -60466.5]}
        state = {'time': 3200, 'world_session': 'w', 'entities': [seed]}
        frame = {'time': 3100, 'world_session': 'w', 'vehicles': []}
        stop = [8155, 70, -60467]

        def observed(s=state, f=frame):
            return _released_seed(s, f, 'cart', 'seed', stop, 3000)

        self.assertEqual(seed, observed())
        for change in ({'uuid': 'other'}, {'health': 0}, {'type': 'minecraft:enderman'},
                       {'pos': [8155.5, 69, -60466.5]}, {'pos': []}):
            self.assertIsNone(observed({**state, 'entities': [{**seed, **change}]}))
        for change in ({'time': 2999}, {'world_session': 'rejoin'},
                       {'vehicles': [{'uuid': 'cart', 'passengers': []}]},
                       {'vehicles': [{'uuid': 'other-cart', 'passengers': [{'uuid': 'seed'}]}]}):
            self.assertIsNone(observed(f={**frame, **change}))
        self.assertIsNone(observed({**state, 'time': 2999}))


    def test_unknown_previous_cart_attempt_is_retained_even_after_expiry(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            old = {'id': 'lost-ack', 'cart_uuid': 'cart', 'expires_at': 1000}
            command = root/'shulker-cart-unload.json'
            command.write_text(json.dumps(old))
            next_intent = {'id': 'new-id', 'cart_uuid': 'cart', 'issued_at': 5000}
            with self.assertRaisesRegex(RuntimeError, 'Original cart attack'):
                _send(SimpleNamespace(root=root), 'shulker-cart-unload', next_intent, root/'new.json')
            self.assertEqual(old, json.loads(command.read_text()))
            self.assertFalse((root/'new.json').exists())

    def test_existing_capture_protection_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            command = root/'capture-target.json'
            command.write_text(json.dumps({'id': 'active-seed'}))
            (root/'capture-target-state.json').write_text(json.dumps({'id': 'active-seed', 'active': True}))
            with self.assertRaisesRegex(RuntimeError, 'previous capture'):
                _send(SimpleNamespace(root=root), 'capture-target', {'id': 'new-seed', 'issued_at': 5000}, root/'new.json')
            self.assertEqual('active-seed', json.loads(command.read_text())['id'])
            self.assertFalse((root/'new.json').exists())

    def test_corrupt_prior_command_fails_closed_while_corrupt_receipt_is_ignored(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'shulker-cart-unload.json').write_text('{bad json')
            with self.assertRaisesRegex(RuntimeError, 'Unreadable prior shulker-cart-unload command'):
                _send(SimpleNamespace(root=root), 'shulker-cart-unload',
                      {'id': 'new-id', 'cart_uuid': 'cart', 'issued_at': 5000}, root/'new.json')
            self.assertFalse((root/'new.json').exists())

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'shulker-cart-unload-state.json').write_text('{half written')
            req = {'id': 'ok-id', 'protocol': 2, 'cart_uuid': 'cart', 'issued_at': 5000}

            class Client:
                def __init__(self, r):
                    self.root = r

                def status(self):
                    (Path(self.root)/'shulker-cart-unload-state.json').write_text(
                        json.dumps({'id': 'ok-id', 'protocol': 2, 'time': 5001, 'phase': 'attack_sent'}))
                    return {}

            receipt = _send(Client(root), 'shulker-cart-unload', req, root/'journal.json')
            self.assertEqual('attack_sent', receipt['phase'])

    def test_unload_validates_wall_sends_protocol_2_and_checks_receipt_protocol(self):
        cart_uuid = '11111111-1111-1111-1111-111111111111'
        seed_uuid = '22222222-2222-2222-2222-222222222222'
        stop = [8155, 70, -60467]

        for bad_wall in ('up', 'down', '', None, 'northwest'):
            with self.assertRaises(ValueError):
                unload(SimpleNamespace(), cart_uuid, seed_uuid, stop, '/tmp/unused.json', temporary_wall=bad_wall)

        state = {
            'server': 'simpcraft.com', 'dimension': 'minecraft:overworld',
            'world_session': 'w', 'player_uuid': 'p', 'guard_armed': True, 'guard_pve_only': True,
            'supervision_lease': {'kind': 'materials', 'id': 'l', 'job_session': 't', 'world_session': 'w', 'revision': 3},
            'game_interaction': {'interaction_serial': 7},
        }
        frame = {'vehicles': [{'id': 42, 'uuid': cart_uuid, 'type': 'minecraft:minecart',
                               'passengers': [{'uuid': seed_uuid, 'type': 'minecraft:shulker'}]}]}
        client = SimpleNamespace(root='/tmp', world='w', task='t', rev=3, status=lambda: state)

        captured = {}
        def fake_send(_client, op, req, _journal):
            captured.update(req)
            return {'id': req['id'], 'protocol': 1, 'time': req['issued_at'] + 10, 'phase': 'attack_sent'}

        with mock.patch('shulker_cart_unload.read_frame', return_value=frame), \
             mock.patch('shulker_cart_unload._send', side_effect=fake_send):
            with self.assertRaisesRegex(RuntimeError, 'Unexpected shulker-cart-unload receipt protocol'):
                unload(client, cart_uuid, seed_uuid, stop, '/tmp/j.json', temporary_wall='east')
        self.assertEqual(2, captured['protocol'])
        self.assertEqual('east', captured['temporary_wall'])

        with mock.patch('shulker_cart_unload.read_frame', return_value=frame), \
             mock.patch('shulker_cart_unload._send', return_value={'phase': 'rejected_preflight', 'detail': None}):
            with self.assertRaisesRegex(RuntimeError, 'Cart attack was not acknowledged'):
                unload(client, cart_uuid, seed_uuid, stop, '/tmp/j2.json')
