package com.example.contacts.api.dto;

import com.example.contacts.domain.value.Address;

/** JSON representation of a contact address. All fields optional. */
public record AddressDto(String street, String city, String region, String postalCode, String country) {

    public static AddressDto fromDomain(Address address) {
        if (address == null) return null;
        return new AddressDto(address.street(), address.city(), address.region(),
                address.postalCode(), address.country());
    }

    /** Returns null when every field is blank, so an all-blank object means "no address". */
    public Address toDomain() {
        if (street == null && city == null && region == null && postalCode == null && country == null) {
            return null;
        }
        if (isBlank(street) && isBlank(city) && isBlank(region) && isBlank(postalCode) && isBlank(country)) {
            return null;
        }
        return new Address(street, city, region, postalCode, country);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
