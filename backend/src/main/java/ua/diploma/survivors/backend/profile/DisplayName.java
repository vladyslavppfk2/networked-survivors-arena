package ua.diploma.survivors.backend.profile;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;
import ua.diploma.survivors.protocol.token.ConnectToken;

/**
 * Ім'я, яке бачать інші гравці. Межа — у байтах, а не символах: ім'я їде всередині connect
 * token-а, де під нього відведено 32 байти UTF-8. Кирилицею це 16 літер.
 */
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = DisplayName.Validator.class)
public @interface DisplayName {

    String message() default "must not be blank, contain control characters or exceed 32 bytes in UTF-8";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<DisplayName, String> {
        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return value == null // null — турбота @NotNull
                    || !value.isBlank()
                    && value.chars().noneMatch(Character::isISOControl)
                    && value.getBytes(StandardCharsets.UTF_8).length <= ConnectToken.MAX_DISPLAY_NAME_BYTES;
        }
    }
}
