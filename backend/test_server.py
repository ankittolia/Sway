import base64
import json
import unittest
from server import decode_request, image_bytes, MAX_IMAGE

class ValidationTests(unittest.TestCase):
    def test_consent_and_images(self):
        jpg = b"\xff\xd8\xffsample"
        value = base64.b64encode(jpg).decode()
        self.assertEqual(decode_request(json.dumps({"person": value, "garment": value, "consent": True})), (jpg, jpg))
        with self.assertRaises(ValueError):
            decode_request(json.dumps({"person": value, "garment": value, "consent": False}))
    def test_invalid(self):
        for value in [None, "%%%", base64.b64encode(b"not an image").decode(), "A" * (MAX_IMAGE * 2)]:
            with self.assertRaises(ValueError):
                image_bytes(value)

if __name__ == "__main__":
    unittest.main()
