import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

from shulker_cart_unload import _released_seed, _send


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
