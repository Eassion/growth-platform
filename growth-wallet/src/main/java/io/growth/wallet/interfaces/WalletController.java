package io.growth.wallet.interfaces;

import static io.growth.shared.web.Identifiers.valid;

import io.growth.wallet.application.PointsWallet;

import org.springframework.web.bind.annotation.*;

@RestController
public class WalletController {
    public record WalletResponse(long points) {}

    private final PointsWallet wallets;

    public WalletController(PointsWallet wallets) {
        this.wallets = wallets;
    }

    @GetMapping("/users/{user}/wallet")
    public WalletResponse wallet(@PathVariable String user) {
        return new WalletResponse(wallets.balance(valid(user)));
    }
}
