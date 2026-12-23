package entity

import "testing"

func TestChannelConfigSanitizeStripchatRegionalProfileURL(t *testing.T) {
	cases := []struct {
		name string
		raw  string
		want string
	}{
		{"regional", "https://es.stripchat.com/Zorrita_Fox", "Zorrita_Fox"},
		{"root domain with slash", "https://stripchat.com/LaraLuxx/", "LaraLuxx"},
		{"spoofed host", "https://stripchat.com.attacker.example/model", "httpsstripchatcomattackerexamplemodel"},
		{"non-Stripchat URL on Chaturbate", "https://es.stripchat.com/model", "httpsesstripchatcommodel"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			config := &ChannelConfig{Site: "stripchat", Username: tc.raw}
			if tc.name == "non-Stripchat URL on Chaturbate" {
				config.Site = "chaturbate"
			}
			config.Sanitize()
			if config.Username != tc.want {
				t.Fatalf("Sanitize username = %q, want %q", config.Username, tc.want)
			}
		})
	}
}
